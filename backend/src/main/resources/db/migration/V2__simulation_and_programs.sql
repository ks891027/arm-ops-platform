-- Robot models: an uploaded URDF package (files live in object storage).
CREATE TABLE robot_models
(
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    name        VARCHAR(100) NOT NULL,
    robot_name  VARCHAR(100) NOT NULL,
    storage_key VARCHAR(255) NOT NULL,   -- prefix in object storage: models/<uuid>/
    urdf_path   VARCHAR(500) NOT NULL,   -- path of the URDF inside the package
    urdf        LONGTEXT     NOT NULL,   -- URDF with mesh paths normalised to package paths
    structure   LONGTEXT     NOT NULL,   -- JSON: links and joints, for the UI
    params      LONGTEXT     NOT NULL,   -- JSON: SimParams (base/tip link, TCP, home, obstacles...)
    warnings    LONGTEXT     NOT NULL,   -- JSON array of strings
    file_count  INT          NOT NULL,
    size_bytes  BIGINT       NOT NULL,
    created_by  BIGINT       NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT robot_models_name_unique UNIQUE (name),
    CONSTRAINT robot_models_created_by_fk FOREIGN KEY (created_by) REFERENCES users (id)
);

-- A robot backed by a simulation runtime points at the model it runs.
ALTER TABLE robots
    ADD model_id BIGINT NULL,
    ADD CONSTRAINT robots_model_fk FOREIGN KEY (model_id) REFERENCES robot_models (id);

-- Missions can be block programs (Blockly): the compiled program and the
-- editor workspace are stored side by side. Old missions keep their steps.
ALTER TABLE missions
    ADD program   LONGTEXT    NULL,
    ADD workspace LONGTEXT    NULL,
    ADD updated_at DATETIME(3) NULL;

ALTER TABLE mission_runs
    ADD current_block VARCHAR(64) NULL;

-- What a running program printed ("log" blocks, step results, errors).
CREATE TABLE run_logs
(
    id         BIGINT AUTO_INCREMENT PRIMARY KEY,
    run_id     BIGINT       NOT NULL,
    block_id   VARCHAR(64)  NULL,
    level      VARCHAR(10)  NOT NULL,
    message    VARCHAR(500) NOT NULL,
    created_at DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT run_logs_run_fk FOREIGN KEY (run_id) REFERENCES mission_runs (id) ON DELETE CASCADE,
    INDEX run_logs_run (run_id, id)
);
