CREATE TABLE identity_roles (
  id CHAR(36) PRIMARY KEY,
  name VARCHAR(64) NOT NULL UNIQUE,
  version BIGINT NOT NULL DEFAULT 1
);
CREATE TABLE identity_role_permissions (
  role_id CHAR(36) NOT NULL,
  permission VARCHAR(80) NOT NULL,
  PRIMARY KEY (role_id,permission),
  FOREIGN KEY (role_id) REFERENCES identity_roles(id) ON DELETE CASCADE
);
CREATE TABLE identity_user_roles (
  user_id CHAR(36) NOT NULL,
  role_id CHAR(36) NOT NULL,
  PRIMARY KEY (user_id,role_id),
  FOREIGN KEY (user_id) REFERENCES users(id) ON DELETE CASCADE,
  FOREIGN KEY (role_id) REFERENCES identity_roles(id)
);
CREATE INDEX ix_identity_role_users ON identity_user_roles(role_id,user_id);

-- Keep existing direct grants on upgrade. A permission may have more than one source.
CREATE VIEW effective_permissions AS
  SELECT user_id,permission FROM permissions
  UNION
  SELECT u.user_id,p.permission FROM identity_user_roles u
    JOIN identity_role_permissions p ON p.role_id=u.role_id;

CREATE TABLE identity_audit_events (
  id CHAR(36) PRIMARY KEY,
  actor_id CHAR(36) NOT NULL,
  action VARCHAR(40) NOT NULL,
  role_id CHAR(36) NOT NULL,
  target_user_id CHAR(36),
  role_name VARCHAR(64) NOT NULL,
  role_version BIGINT NOT NULL,
  granted_permissions VARCHAR(1500) NOT NULL,
  request_id VARCHAR(64) NOT NULL,
  created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6)
);
CREATE INDEX ix_identity_audit_time ON identity_audit_events(created_at);
