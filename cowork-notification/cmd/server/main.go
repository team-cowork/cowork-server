package main

import (
	"context"
	"log/slog"
	"net/http"
	"os"
	"os/signal"
	"sync"
	"syscall"
	"time"

	"github.com/go-chi/chi/v5"
	chimiddleware "github.com/go-chi/chi/v5/middleware"
	"gorm.io/driver/sqlite"
	"gorm.io/gorm"
	gormlogger "gorm.io/gorm/logger"

	"github.com/cowork/cowork-notification/internal/apidoc"
	"github.com/cowork/cowork-notification/internal/config"
	"github.com/cowork/cowork-notification/internal/domain/delivery"
	installationdomain "github.com/cowork/cowork-notification/internal/domain/installation"
	"github.com/cowork/cowork-notification/internal/health"
	"github.com/cowork/cowork-notification/internal/infra/fcm"
	kafkainfra "github.com/cowork/cowork-notification/internal/infra/kafka"
	sqliteinfra "github.com/cowork/cowork-notification/internal/infra/sqlite"
	sseinfra "github.com/cowork/cowork-notification/internal/infra/sse"
	"github.com/cowork/cowork-notification/internal/middleware"
	"github.com/cowork/cowork-notification/internal/monitoring"
	"github.com/cowork/cowork-notification/pkg/logger"
)

func main() {
	logger.Init("cowork-notification")

	swaggerHandler, err := apidoc.NewHandler()
	if err != nil {
		slog.Error("Initialize OpenAPI documentation", "err", err)
		os.Exit(1)
	}

	cfg, err := config.Load()
	if err != nil {
		slog.Error("config load failed", "err", err)
		os.Exit(1)
	}

	// SQLite compares DATETIME values as text, so every stored time must share the UTC offset.
	db, err := gorm.Open(sqlite.Open(cfg.DBDSN), &gorm.Config{
		NowFunc: func() time.Time { return time.Now().UTC() },
		// gorm 기본 로거는 stdout에 plain text를 남기므로 JSON 로그 규약을 따르는 slog로 보낸다.
		Logger: gormlogger.NewSlogLogger(logger.Default, gormlogger.Config{
			SlowThreshold:             200 * time.Millisecond,
			LogLevel:                  gormlogger.Warn,
			IgnoreRecordNotFoundError: true,
			ParameterizedQueries:      true,
		}),
	})
	if err != nil {
		slog.Error("sqlite open failed", "err", err)
		os.Exit(1)
	}
	sqlDB, err := db.DB()
	if err != nil {
		slog.Error("sqlite open failed", "err", err)
		os.Exit(1)
	}
	sqlDB.SetMaxOpenConns(1)
	monitoring.RegisterSQLite(sqlDB, cfg.DBPath)
	if err := sqliteinfra.Migrate(context.Background(), db); err != nil {
		slog.Error("sqlite migration failed", "err", err)
		os.Exit(1)
	}

	fcmCtx, fcmCancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer fcmCancel()
	fcmSender, err := fcm.NewSender(fcmCtx, cfg.FCMCredentialsJSON, cfg.FCMDataOnly)
	if err != nil {
		slog.Error("fcm init failed", "err", err)
		os.Exit(1)
	}

	repo := sqliteinfra.NewInstallationRepository(db)
	deliveryRepo := sqliteinfra.NewDeliveryRepository(db)
	eventInbox := sqliteinfra.NewEventInboxRepository(db)
	projectionRepo := sqliteinfra.NewProjectionRepository(db)
	svc := installationdomain.NewService(repo, fcmSender, projectionRepo, deliveryRepo)
	handler := installationdomain.NewHandler(svc)
	deliveryWorker := delivery.NewWorker(deliveryRepo, repo, repo, fcmSender, eventInbox)

	sseHub := sseinfra.NewHub()
	projectionReadiness := health.NewReadiness()
	notificationConsumer := kafkainfra.NewConsumer(
		cfg.KafkaSecurity,
		cfg.KafkaBrokers,
		cfg.KafkaTopicNotify,
		cfg.KafkaGroupID,
		svc,
		eventInbox,
		projectionRepo,
		projectionRepo,
		sseHub,
		projectionReadiness,
	)
	projectionConsumer, err := kafkainfra.NewProjectionConsumer(
		cfg.KafkaSecurity,
		cfg.KafkaBrokers,
		cfg.KafkaProjectionGroupID,
		kafkainfra.ProjectionTopics{
			ChannelNotification: cfg.KafkaTopicChannelNotification,
			UserProfile:         cfg.KafkaTopicUserProfile,
			TeamLifecycle:       cfg.KafkaTopicTeamLifecycle,
			AccountSetting:      cfg.KafkaTopicAccountSetting,
			TeamSetting:         cfg.KafkaTopicTeamSetting,
		},
		projectionRepo,
		projectionReadiness,
	)
	if err != nil {
		slog.Error("projection kafka consumer init failed", "err", err)
		os.Exit(1)
	}

	r := chi.NewRouter()
	r.Use(chimiddleware.RequestID)
	r.Use(middleware.Recoverer)
	r.Use(monitoring.HTTPMetricsMiddleware)
	r.Get("/health", health.Handler)
	r.Get("/health/ready", health.ReadyHandler(projectionReadiness))
	r.Get("/metrics", monitoring.Handler)
	r.Get("/v3/api-docs", swaggerHandler)
	r.Get("/swagger/*", swaggerHandler)

	r.Group(func(r chi.Router) {
		r.Use(middleware.ExtractAuthUser)
		r.Post("/notifications/installations", handler.RegisterInstallation)
		r.Delete("/notifications/installations/{fid}", handler.DeleteInstallation)
		r.Get("/notifications/stream", sseinfra.Handler(sseHub))
	})

	srv := &http.Server{
		Addr:    ":" + cfg.Port,
		Handler: r,
	}

	done := make(chan os.Signal, 1)
	serverErrCh := make(chan error, 1)
	signal.Notify(done, syscall.SIGINT, syscall.SIGTERM)
	exitCode := 0

	consumerCtx, consumerCancel := context.WithCancel(context.Background())
	var workers sync.WaitGroup
	workers.Go(func() {
		slog.Info("notification kafka consumer waiting for projection barrier", "topic", cfg.KafkaTopicNotify)
		notificationConsumer.Start(consumerCtx)
		if err := notificationConsumer.Close(); err != nil {
			slog.Error("notification kafka consumer close error", "err", err)
		}
	})
	workers.Go(func() {
		slog.Info("fcm delivery retry worker starting")
		deliveryWorker.Run(consumerCtx)
	})
	workers.Go(func() {
		slog.Info(
			"projection kafka consumer starting",
			"channelPreferenceTopic", cfg.KafkaTopicChannelNotification,
			"userProfileTopic", cfg.KafkaTopicUserProfile,
			"teamLifecycleTopic", cfg.KafkaTopicTeamLifecycle,
			"accountSettingTopic", cfg.KafkaTopicAccountSetting,
			"teamSettingTopic", cfg.KafkaTopicTeamSetting,
		)
		projectionConsumer.Start(consumerCtx)
		if err := projectionConsumer.Close(); err != nil {
			slog.Error("projection kafka consumer close error", "err", err)
		}
	})

	go func() {
		slog.Info("cowork-notification starting", "port", cfg.Port)
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			serverErrCh <- err
		}
	}()

	select {
	case sig := <-done:
		slog.Info("shutting down", "signal", sig.String())
	case err := <-serverErrCh:
		slog.Error("server error", "err", err)
		exitCode = 1
	}

	shutdownCtx, shutdownCancel := context.WithTimeout(context.Background(), 10*time.Second)
	defer shutdownCancel()

	consumerCancel()
	if err := srv.Shutdown(shutdownCtx); err != nil {
		slog.Error("server shutdown error", "err", err)
	}
	workersDone := make(chan struct{})
	go func() {
		workers.Wait()
		close(workersDone)
	}()
	select {
	case <-workersDone:
	case <-shutdownCtx.Done():
		slog.Warn("workers did not stop before shutdown timeout")
	}

	slog.Info("shutdown complete")
	if exitCode != 0 {
		os.Exit(exitCode)
	}
}
