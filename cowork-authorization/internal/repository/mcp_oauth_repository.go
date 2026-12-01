package repository

import (
	"context"
	"database/sql"
	"errors"
	"time"

	"gorm.io/gorm"
	"gorm.io/gorm/clause"

	"github.com/cowork/authorization/internal/domain"
)

// MCPOAuthRepository stores MCP OAuth consents and refresh tokens.
// Every transaction locks the consent row before its refresh token rows to keep one lock order.
type MCPOAuthRepository struct {
	db *gorm.DB
}

func NewMCPOAuthRepository(db *gorm.DB) *MCPOAuthRepository {
	return &MCPOAuthRepository{db: db}
}

func (r *MCPOAuthRepository) UpsertActiveConsent(ctx context.Context, consent *domain.OAuthConsent) error {
	updates := map[string]any{
		"client_name":  consent.ClientName,
		"scopes":       consent.Scopes,
		"resource":     consent.Resource,
		"consented_at": consent.ConsentedAt,
	}
	return r.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		var existing domain.OAuthConsent
		err := tx.Clauses(clause.Locking{Strength: "UPDATE"}).
			Where("user_id = ? AND client_id = ? AND revoked_at IS NULL AND active = 1", consent.UserID, consent.ClientID).
			Order("id DESC").Take(&existing).Error
		if errors.Is(err, gorm.ErrRecordNotFound) {
			// A concurrent first approval can insert after the locking read misses.
			updates["id"] = gorm.Expr("LAST_INSERT_ID(id)")
			if err := tx.Clauses(clause.OnConflict{DoUpdates: clause.Assignments(updates)}).Create(consent).Error; err != nil {
				return err
			}
			if consent.ID == 0 {
				// GORM skips the insert ID when the duplicate-key update changes no fields.
				return tx.Raw("SELECT LAST_INSERT_ID()").Scan(&consent.ID).Error
			}
			return nil
		}
		if err != nil {
			return err
		}
		if err := tx.Model(&existing).Updates(updates).Error; err != nil {
			return err
		}
		consent.ID = existing.ID
		return nil
	}, &sql.TxOptions{Isolation: sql.LevelReadCommitted})
}

func (r *MCPOAuthRepository) ListActiveConsentsByUser(ctx context.Context, userID int64) ([]domain.OAuthConsent, error) {
	consents := []domain.OAuthConsent{}
	err := r.db.WithContext(ctx).
		Where("user_id = ? AND revoked_at IS NULL", userID).
		Order("consented_at DESC, id DESC").
		Find(&consents).Error
	return consents, err
}

// RevokeConsentAndTokens reports false when the user has no unrevoked consent with the ID.
func (r *MCPOAuthRepository) RevokeConsentAndTokens(ctx context.Context, consentID, userID int64, at time.Time) (bool, error) {
	revoked := false
	err := r.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		result := tx.Model(&domain.OAuthConsent{}).
			Where("id = ? AND user_id = ? AND revoked_at IS NULL", consentID, userID).
			Update("revoked_at", at)
		if result.Error != nil || result.RowsAffected == 0 {
			return result.Error
		}
		revoked = true
		return revokeConsentTokens(tx, consentID, at)
	})
	return revoked, err
}

func revokeConsentTokens(tx *gorm.DB, consentID int64, at time.Time) error {
	return tx.Model(&domain.OAuthRefreshToken{}).
		Where("consent_id = ? AND revoked_at IS NULL", consentID).
		Update("revoked_at", at).Error
}

// IssueRefreshTokenForConsent stores the first refresh token of an authorization code exchange.
func (r *MCPOAuthRepository) IssueRefreshTokenForConsent(
	ctx context.Context,
	consentID int64,
	token *domain.OAuthRefreshToken,
	usedAt time.Time,
) error {
	return r.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		result := tx.Model(&domain.OAuthConsent{}).
			Where("id = ? AND revoked_at IS NULL", consentID).
			Update("last_used_at", usedAt)
		if result.Error != nil {
			return result.Error
		}
		if result.RowsAffected == 0 {
			return domain.ErrOAuthConsentRevoked
		}
		token.ConsentID = consentID
		token.CreatedAt = usedAt
		return tx.Create(token).Error
	})
}

// RotateRefreshToken replaces the refresh token with a new one. When an already replaced token comes back,
// it commits the revocation of every refresh token of the consent and returns domain.ErrOAuthRefreshTokenReused.
func (r *MCPOAuthRepository) RotateRefreshToken(
	ctx context.Context,
	oldHash, clientID, resource, requestedScope, newHash string,
	newExpiresAt, now time.Time,
) (*domain.RotatedOAuthGrant, error) {
	var grant *domain.RotatedOAuthGrant
	reused := false
	err := r.db.WithContext(ctx).Transaction(func(tx *gorm.DB) error {
		var probe domain.OAuthRefreshToken
		if err := tx.Select("consent_id").Where("token_hash = ?", oldHash).Take(&probe).Error; err != nil {
			if errors.Is(err, gorm.ErrRecordNotFound) {
				return domain.ErrOAuthInvalidGrant
			}
			return err
		}
		var consent domain.OAuthConsent
		if err := tx.Clauses(clause.Locking{Strength: "UPDATE"}).Take(&consent, probe.ConsentID).Error; err != nil {
			return err
		}
		var token domain.OAuthRefreshToken
		if err := tx.Clauses(clause.Locking{Strength: "UPDATE"}).
			Where("token_hash = ?", oldHash).Take(&token).Error; err != nil {
			if errors.Is(err, gorm.ErrRecordNotFound) {
				return domain.ErrOAuthInvalidGrant
			}
			return err
		}

		scopes, err := token.RotationScopes(consent, clientID, resource, requestedScope, now)
		if errors.Is(err, domain.ErrOAuthRefreshTokenReused) {
			reused = true
			return revokeConsentTokens(tx, consent.ID, now)
		}
		if err != nil {
			return err
		}

		if err := tx.Model(&domain.OAuthRefreshToken{}).Where("id = ?", token.ID).
			Update("replaced_at", now).Error; err != nil {
			return err
		}
		if err := tx.Create(&domain.OAuthRefreshToken{
			ConsentID: consent.ID,
			TokenHash: newHash,
			Scopes:    domain.JoinAgentScopes(scopes),
			Resource:  token.Resource,
			ExpiresAt: newExpiresAt,
			CreatedAt: now,
		}).Error; err != nil {
			return err
		}
		if err := tx.Model(&domain.OAuthConsent{}).Where("id = ?", consent.ID).
			Update("last_used_at", now).Error; err != nil {
			return err
		}
		grant = &domain.RotatedOAuthGrant{UserID: consent.UserID, Scopes: scopes, Resource: token.Resource}
		return nil
	})
	if err != nil {
		return nil, err
	}
	if reused {
		return nil, domain.ErrOAuthRefreshTokenReused
	}
	return grant, nil
}

// DeleteExpiredRefreshTokens removes refresh tokens that can no longer be used or detect reuse.
func (r *MCPOAuthRepository) DeleteExpiredRefreshTokens(ctx context.Context, now time.Time) error {
	return r.db.WithContext(ctx).Where("expires_at < ?", now).Delete(&domain.OAuthRefreshToken{}).Error
}
