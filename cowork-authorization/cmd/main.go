package main

import (
	"context"
	"io"
	"log/slog"
	"net"
	"net/http"
	"os"
	"os/signal"
	"runtime"
	"runtime/debug"
	"syscall"
	"time"

	"github.com/gin-gonic/gin"
	"github.com/prometheus/client_golang/prometheus/promhttp"
	"gorm.io/driver/mysql"
	"gorm.io/gorm"
	gormlogger "gorm.io/gorm/logger"

	"github.com/cowork/authorization/internal/apidoc"
	"github.com/cowork/authorization/internal/config"
	"github.com/cowork/authorization/internal/handler"
	kafkainfra "github.com/cowork/authorization/internal/infra/kafka"
	mysqlinfra "github.com/cowork/authorization/internal/infra/mysql"
	redisinfra "github.com/cowork/authorization/internal/infra/redis"
	"github.com/cowork/authorization/internal/monitoring"
	"github.com/cowork/authorization/internal/repository"
	"github.com/cowork/authorization/internal/service"
	"github.com/cowork/authorization/pkg/logger"
)

const (
	healthPath          = "/health"
	healthTrailingPath  = "/health/"
	metricsPath         = "/metrics"
	metricsTrailingPath = "/metrics/"
)

func main() {
	logger.Init("cowork-authorization")

	swaggerHandler, err := apidoc.NewHandler()
	if err != nil {
		slog.Error("Initialize OpenAPI documentation", "err", err)
		os.Exit(1)
	}
	// Route Gin request and error logs through the slog JSON handler so they match the stdout log format.
	// Added 2026-11-02 by Jongyun Jeong (jyx-07, 9th cohort).
	gin.DefaultWriter = slog.NewLogLogger(logger.Default.Handler(), slog.LevelInfo).Writer()
	gin.DefaultErrorWriter = slog.NewLogLogger(logger.Default.Handler(), slog.LevelError).Writer()

	cfg, err := config.Load()
	if err != nil {
		slog.Error("failed to load config", "err", err)
		os.Exit(1)
	}

	// gorm 기본 로거는 stdout에 plain text를 남기므로 JSON 로그 규약을 따르는 slog로 보낸다.
	db, err := gorm.Open(mysql.Open(cfg.DBDSN), &gorm.Config{
		Logger: gormlogger.NewSlogLogger(logger.Default, gormlogger.Config{
			SlowThreshold:             200 * time.Millisecond,
			LogLevel:                  gormlogger.Warn,
			IgnoreRecordNotFoundError: true,
		}),
	})
	if err != nil {
		slog.Error("failed to connect to database", "err", err)
		os.Exit(1)
	}

	sqlDB, err := db.DB()
	if err != nil {
		slog.Error("failed to get sql.DB", "err", err)
		os.Exit(1)
	}
	sqlDB.SetMaxIdleConns(10)
	sqlDB.SetMaxOpenConns(100)
	sqlDB.SetConnMaxLifetime(time.Hour)
	if err := sqlDB.Ping(); err != nil {
		slog.Error("database is not reachable", "err", err)
		os.Exit(1)
	}
	if err := mysqlinfra.Migrate(context.Background(), db, cfg.DBDSN); err != nil {
		slog.Error("failed to migrate schema", "err", err)
		os.Exit(1)
	}
	refreshTokenRepo := repository.NewRefreshTokenRepository(db)
	webhookInbox := repository.NewWebhookInboxRepository(sqlDB)
	identityOperationRepo := repository.NewUserIdentityOperationRepository(db)
	kafkaProducer := kafkainfra.NewProducer(cfg.KafkaSecurity, cfg.KafkaBootstrapServers)
	if err := refreshTokenRepo.DeleteExpiredSessions(
		context.Background(),
		time.Now().UTC().Truncate(time.Microsecond),
		cfg.KafkaTopicUserPresence,
	); err != nil {
		slog.Error("failed to reconcile expired refresh sessions", "err", err)
		os.Exit(1)
	}

	tokenSvc := service.NewTokenService(cfg)
	identityCoordinator := service.NewUserIdentityCoordinator(
		identityOperationRepo,
		config.ProviderCommandTopic,
		cfg.KafkaIdentityCommandTimeout,
	)
	loginAttempts := redisinfra.NewLoginAttemptStore(net.JoinHostPort(cfg.RedisHost, cfg.RedisPort))
	defer func() { _ = loginAttempts.Close() }()
	login, err := service.NewDataGSMLogin(cfg, loginAttempts, nil)
	if err != nil {
		slog.Error("failed to configure DataGSM login", "err", err)
		os.Exit(1)
	}
	defer login.Close()
	githubLogin, err := service.NewGitHubLogin(cfg, loginAttempts, nil)
	if err != nil {
		slog.Error("failed to configure GitHub login", "err", err)
		os.Exit(1)
	}
	authSvc := service.NewAuthService(cfg, identityCoordinator, refreshTokenRepo, tokenSvc, login, githubLogin)
	outboxRelay := kafkainfra.NewOutboxRelay(sqlDB, kafkaProducer)
	snapshotBarrierPublisher := kafkainfra.NewSnapshotBarrierPublisher(
		sqlDB,
		cfg.KafkaTopicUserPresence,
		kafkaProducer,
	)
	identityResultConsumer := kafkainfra.NewIdentityResultConsumer(
		cfg.KafkaSecurity,
		cfg.KafkaBootstrapServers,
		config.ProviderResultTopic,
		config.ProviderResultGroup,
		config.ProviderResultDLT,
		identityOperationRepo,
		kafkaProducer,
	)
	outboxCtx, stopOutboxRelay := context.WithCancel(context.Background())
	outboxDone := make(chan struct{})
	go func() {
		defer close(outboxDone)
		outboxRelay.Run(outboxCtx)
	}()
	snapshotBarrierDone := make(chan struct{})
	go func() {
		defer close(snapshotBarrierDone)
		snapshotBarrierPublisher.Run(outboxCtx)
	}()
	identityResultDone := make(chan struct{})
	go func() {
		defer close(identityResultDone)
		identityResultConsumer.Run(outboxCtx)
	}()

	webhookMaintenanceDone := make(chan struct{})
	go func() {
		defer close(webhookMaintenanceDone)
		webhookInbox.RunMaintenance(outboxCtx)
	}()

	eventSvc := service.NewEventService(cfg, webhookInbox)
	webhookStreamConsumer := redisinfra.NewWebhookStreamConsumer(net.JoinHostPort(cfg.RedisHost, cfg.RedisPort), eventSvc)
	webhookStreamDone := make(chan struct{})
	go func() {
		defer close(webhookStreamDone)
		webhookStreamConsumer.Run(outboxCtx)
	}()

	authHandler := handler.NewAuthHandler(authSvc)
	agentTokenHandler := handler.NewAgentTokenHandler(
		service.NewAgentTokenService(repository.NewAgentTokenRepository(db), tokenSvc),
	)
	eventHandler := handler.NewEventHandler(eventSvc)
	mcpOAuthRepo := repository.NewMCPOAuthRepository(db)
	mcpOAuthState := redisinfra.NewMCPOAuthStore(net.JoinHostPort(cfg.RedisHost, cfg.RedisPort))
	defer func() { _ = mcpOAuthState.Close() }()
	mcpOAuthHandler := handler.NewMCPOAuthHandler(service.NewMCPOAuthService(
		cfg, service.NewClientMetadataFetcher(), mcpOAuthState, mcpOAuthRepo, tokenSvc,
	))

	router := gin.New()
	router.Use(gin.LoggerWithConfig(gin.LoggerConfig{
		SkipPaths: []string{healthPath, healthTrailingPath, metricsPath, metricsTrailingPath},
	}))
	// gin.Recovery's request dump masks only Authorization, so it would log X-Cowork-Agent-Token in plain text.
	router.Use(gin.CustomRecoveryWithWriter(io.Discard, func(c *gin.Context, rec any) {
		exceptionType := "GoPanic"
		if _, ok := rec.(runtime.Error); ok {
			exceptionType = "GoRuntimeError"
		}
		slog.Error("Panic recovered", "panic", rec, "exception_type", exceptionType, "stack_trace", string(debug.Stack()))
		c.AbortWithStatus(http.StatusInternalServerError)
	}))
	router.Use(monitoring.HTTPMetricsMiddleware())

	router.GET(healthPath, handler.Health)
	router.GET(metricsPath, gin.WrapH(promhttp.Handler()))
	router.GET("/v3/api-docs", gin.WrapH(swaggerHandler))
	router.GET("/swagger/*any", gin.WrapH(swaggerHandler))

	router.POST("/internal/dev-signin", authHandler.DevSignIn)
	auth := router.Group("/auth")
	{
		auth.POST("/authorize", authHandler.Authorize)
		auth.POST("/callback", authHandler.Callback)
		auth.POST("/refresh", authHandler.Refresh)
		auth.POST("/signout", handler.RequireUserID(), authHandler.Logout)
		auth.POST("/link/authorize", handler.RequireUserID(), authHandler.LinkAuthorize)
		auth.POST("/link/callback", handler.RequireUserID(), authHandler.LinkCallback)
		auth.POST("/agent-tokens", handler.RequireUserID(), agentTokenHandler.Create)
		auth.GET("/agent-tokens", handler.RequireUserID(), agentTokenHandler.List)
		auth.DELETE("/agent-tokens/:id", handler.RequireUserID(), agentTokenHandler.Revoke)
		auth.POST("/agent-tokens/exchange", agentTokenHandler.Exchange)
	}

	mcpOAuthHandler.Register(router)

	events := router.Group("/events")
	{
		events.POST("/datagsm", eventHandler.DataGSMWebhook)
	}

	srv := &http.Server{
		Addr:    ":" + cfg.Port,
		Handler: router,
	}

	go func() {
		slog.Info("cowork-authorization listening", "port", cfg.Port)
		if err := srv.ListenAndServe(); err != nil && err != http.ErrServerClosed {
			slog.Error("server error", "err", err)
			os.Exit(1)
		}
	}()

	stopCleanup := make(chan struct{})
	go func() {
		ticker := time.NewTicker(time.Hour)
		defer ticker.Stop()
		for {
			select {
			case <-ticker.C:
				if err := refreshTokenRepo.DeleteExpiredSessions(
					context.Background(),
					time.Now().UTC().Truncate(time.Microsecond),
					cfg.KafkaTopicUserPresence,
				); err != nil {
					slog.Error("failed to reconcile expired refresh sessions", "err", err)
				}
				if err := mcpOAuthRepo.DeleteExpiredRefreshTokens(
					context.Background(),
					time.Now().UTC().Truncate(time.Microsecond),
				); err != nil {
					slog.Error("Delete expired MCP OAuth refresh tokens", "err", err)
				}
			case <-stopCleanup:
				return
			}
		}
	}()

	quit := make(chan os.Signal, 1)
	signal.Notify(quit, syscall.SIGINT, syscall.SIGTERM)
	<-quit
	close(stopCleanup)

	slog.Info("shutting down server")

	ctx, cancel := context.WithTimeout(context.Background(), 5*time.Second)
	defer cancel()
	if err := srv.Shutdown(ctx); err != nil {
		slog.Error("server forced to shutdown", "err", err)
		os.Exit(1)
	}
	stopOutboxRelay()
	select {
	case <-webhookStreamDone:
	case <-time.After(5 * time.Second):
		slog.Warn("Webhook stream consumer did not stop within 5 seconds")
	}
	select {
	case <-webhookMaintenanceDone:
	case <-time.After(5 * time.Second):
		slog.Warn("Webhook maintenance did not stop within 5 seconds")
	}
	if err := identityResultConsumer.Close(); err != nil {
		slog.Error("failed to close user identity result consumer", "err", err)
	}
	select {
	case <-outboxDone:
	case <-time.After(5 * time.Second):
		slog.Warn("authorization outbox relay did not stop within 5 seconds")
	}
	select {
	case <-snapshotBarrierDone:
	case <-time.After(5 * time.Second):
		slog.Warn("authorization snapshot marker publisher did not stop within 5 seconds")
	}
	select {
	case <-identityResultDone:
	case <-time.After(5 * time.Second):
		slog.Warn("authorization identity result consumer did not stop within 5 seconds")
	}
	if err := kafkaProducer.Close(); err != nil {
		slog.Error("failed to close Kafka producer", "err", err)
	}
	slog.Info("server exited")
}
