ALTER TABLE notifications ADD COLUMN mail_claim CHAR(36) NULL;
ALTER TABLE notifications ADD COLUMN mail_error VARCHAR(48) NULL;
CREATE INDEX ix_mail_pending ON notifications(mail_state,next_attempt);
CREATE INDEX ix_notification_inbox ON notifications(user_id,created_at);

CREATE TABLE notification_audit_events (
  id CHAR(36) PRIMARY KEY,
  notification_id CHAR(36) NOT NULL,
  actor_id VARCHAR(50) NOT NULL,
  action VARCHAR(48) NOT NULL,
  request_id VARCHAR(64) NOT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
  FOREIGN KEY (notification_id) REFERENCES notifications(id)
);
CREATE INDEX ix_notice_audit ON notification_audit_events(notification_id,created_at);
