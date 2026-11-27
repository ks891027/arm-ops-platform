CREATE TABLE users
(
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    name       VARCHAR(100) NOT NULL,
    email      VARCHAR(255) NOT NULL,
    password   VARCHAR(100) NOT NULL,
    role       VARCHAR(20)  NOT NULL,
    created_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT users_email_unique UNIQUE (email)
);

-- One row per arm. base_url points at that arm's web_console (or the mock).
CREATE TABLE robots
(
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    name       VARCHAR(100) NOT NULL,
    base_url   VARCHAR(255) NOT NULL,
    enabled    BOOLEAN      NOT NULL DEFAULT TRUE,
    created_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT robots_name_unique UNIQUE (name)
);

-- Every /arm_status change and online/offline transition seen by the poller.
CREATE TABLE robot_events
(
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    robot_id        BIGINT       NOT NULL,
    status          VARCHAR(255) NOT NULL,
    previous_status VARCHAR(255) NULL,
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT robot_events_robot_fk FOREIGN KEY (robot_id) REFERENCES robots (id) ON DELETE CASCADE,
    INDEX robot_events_robot_time (robot_id, created_at)
);

-- Named joint-space targets (6 joints, radians, stored as a JSON array).
CREATE TABLE poses
(
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    name       VARCHAR(100) NOT NULL,
    joints     VARCHAR(255) NOT NULL,
    created_by BIGINT       NULL,
    created_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT poses_name_unique UNIQUE (name),
    CONSTRAINT poses_created_by_fk FOREIGN KEY (created_by) REFERENCES users (id)
);

CREATE TABLE missions
(
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    name        VARCHAR(100) NOT NULL,
    description VARCHAR(500) NULL,
    created_by  BIGINT       NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT missions_name_unique UNIQUE (name),
    CONSTRAINT missions_created_by_fk FOREIGN KEY (created_by) REFERENCES users (id)
);

CREATE TABLE mission_steps
(
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    mission_id BIGINT      NOT NULL,
    step_order INT         NOT NULL,
    pose_id    BIGINT      NOT NULL,
    speed      VARCHAR(10) NOT NULL,
    CONSTRAINT mission_steps_mission_fk FOREIGN KEY (mission_id) REFERENCES missions (id) ON DELETE CASCADE,
    CONSTRAINT mission_steps_pose_fk FOREIGN KEY (pose_id) REFERENCES poses (id),
    CONSTRAINT mission_steps_order_unique UNIQUE (mission_id, step_order)
);

CREATE TABLE mission_runs
(
    id              BIGINT AUTO_INCREMENT PRIMARY KEY,
    mission_id      BIGINT       NOT NULL,
    robot_id        BIGINT       NOT NULL,
    status          VARCHAR(20)  NOT NULL,
    current_step    INT          NULL,
    total_steps     INT          NOT NULL,
    message         VARCHAR(500) NULL,
    requested_by    BIGINT       NULL,
    created_at      DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    started_at      DATETIME(3)  NULL,
    finished_at     DATETIME(3)  NULL,
    -- = robot_id while QUEUED/RUNNING, NULL once finished. The unique index
    -- lets the database guarantee "one active run per robot" (MariaDB has no
    -- partial indexes, but allows many NULLs in a unique index).
    active_robot_id BIGINT       NULL,
    version         BIGINT       NOT NULL DEFAULT 0,
    CONSTRAINT mission_runs_mission_fk FOREIGN KEY (mission_id) REFERENCES missions (id),
    CONSTRAINT mission_runs_robot_fk FOREIGN KEY (robot_id) REFERENCES robots (id),
    CONSTRAINT mission_runs_user_fk FOREIGN KEY (requested_by) REFERENCES users (id),
    CONSTRAINT mission_runs_one_active_per_robot UNIQUE (active_robot_id),
    INDEX mission_runs_status (status)
);

-- Files in object storage (MinIO / S3): bags, photos, controller logs.
CREATE TABLE attachments
(
    id           BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id       BIGINT       NOT NULL,
    object_key   VARCHAR(500) NOT NULL,
    filename     VARCHAR(255) NOT NULL,
    content_type VARCHAR(100) NOT NULL,
    size_bytes   BIGINT       NOT NULL,
    uploaded_by  BIGINT       NULL,
    created_at   DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT attachments_run_fk FOREIGN KEY (run_id) REFERENCES mission_runs (id),
    CONSTRAINT attachments_user_fk FOREIGN KEY (uploaded_by) REFERENCES users (id)
);

-- Who did what, append-only.
CREATE TABLE audit_logs
(
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    actor_id    BIGINT       NULL,
    actor_email VARCHAR(255) NULL,
    action      VARCHAR(50)  NOT NULL,
    target_type VARCHAR(50)  NULL,
    target_id   VARCHAR(50)  NULL,
    detail      VARCHAR(1000) NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX audit_logs_time (created_at)
);
