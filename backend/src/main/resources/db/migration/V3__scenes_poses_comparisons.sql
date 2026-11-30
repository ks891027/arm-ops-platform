-- Scenes: the world a simulated arm works in (floor, tables, fixtures, imported
-- CAD meshes) and where the arm is mounted. Shared by every arm, so the same
-- task can be tried on different arms in the same scene.
CREATE TABLE scenes
(
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    name        VARCHAR(100) NOT NULL,
    description VARCHAR(500) NULL,
    data        LONGTEXT     NOT NULL,   -- JSON: SceneData (mount, floor, objects)
    files       LONGTEXT     NOT NULL,   -- JSON: uploaded mesh files [{name, sizeBytes}]
    storage_key VARCHAR(255) NOT NULL,   -- prefix in object storage for mesh files: scenes/<uuid>/
    created_by  BIGINT       NULL,
    created_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    updated_at  DATETIME(3)  NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    CONSTRAINT scenes_name_unique UNIQUE (name),
    CONSTRAINT scenes_created_by_fk FOREIGN KEY (created_by) REFERENCES users (id)
);

-- A robot is now "the simulator instance of a model": one per model. It holds
-- a simulation runtime (base_url) only while it is simulating; runtimes are a
-- shared pool and an idle one is taken over by the next arm that needs it.
ALTER TABLE robots
    MODIFY base_url VARCHAR(255) NULL,
    ADD scene_id     BIGINT      NULL,
    ADD last_used_at DATETIME(3) NULL,
    ADD CONSTRAINT robots_scene_fk FOREIGN KEY (scene_id) REFERENCES scenes (id) ON DELETE SET NULL;

-- Robots without a model (the old mock / web_console arms) are retired, and
-- older databases may have several robots per model: keep the first one.
UPDATE robots SET enabled = FALSE WHERE model_id IS NULL;
UPDATE robots r
    JOIN (SELECT model_id, MIN(id) AS keep_id FROM robots WHERE model_id IS NOT NULL GROUP BY model_id) k
    ON r.model_id = k.model_id
SET r.model_id = NULL, r.enabled = FALSE
WHERE r.id <> k.keep_id;
ALTER TABLE robots ADD CONSTRAINT robots_model_unique UNIQUE (model_id);

-- Poses are shared by all arms: any number of joints, plus where the tool
-- was (world frame) so arms with other kinematics can go to the same place.
ALTER TABLE poses
    MODIFY joints VARCHAR(2000) NOT NULL,
    ADD tcp      VARCHAR(500) NULL,     -- JSON {"xyz": [m], "rpy": [rad]}
    ADD model_id BIGINT       NULL,     -- the arm it was taught on, if any
    ADD CONSTRAINT poses_model_fk FOREIGN KEY (model_id) REFERENCES robot_models (id) ON DELETE SET NULL;

-- "Can these arms do this task in this scene?": one run per arm.
CREATE TABLE comparisons
(
    id          BIGINT AUTO_INCREMENT PRIMARY KEY,
    mission_id  BIGINT      NOT NULL,
    scene_id    BIGINT      NULL,
    status      VARCHAR(20) NOT NULL,   -- QUEUED, RUNNING, DONE, CANCELED, FAILED
    results     LONGTEXT    NOT NULL,   -- JSON array, one entry per arm (see ComparisonEntry)
    created_by  BIGINT      NULL,
    created_at  DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    finished_at DATETIME(3) NULL,
    CONSTRAINT comparisons_mission_fk FOREIGN KEY (mission_id) REFERENCES missions (id) ON DELETE CASCADE,
    CONSTRAINT comparisons_scene_fk FOREIGN KEY (scene_id) REFERENCES scenes (id) ON DELETE SET NULL,
    CONSTRAINT comparisons_user_fk FOREIGN KEY (created_by) REFERENCES users (id)
);

ALTER TABLE mission_runs
    ADD scene_id      BIGINT NULL,
    ADD comparison_id BIGINT NULL,
    ADD CONSTRAINT mission_runs_scene_fk FOREIGN KEY (scene_id) REFERENCES scenes (id) ON DELETE SET NULL,
    ADD CONSTRAINT mission_runs_comparison_fk FOREIGN KEY (comparison_id) REFERENCES comparisons (id) ON DELETE SET NULL;
