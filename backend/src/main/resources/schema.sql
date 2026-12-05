CREATE TABLE IF NOT EXISTS victim (
    node_id        VARCHAR(12) PRIMARY KEY,
    record_version BIGINT      NOT NULL,
    created_at     BIGINT      NOT NULL,
    lat            DOUBLE PRECISION,
    lon            DOUBLE PRECISION,
    accuracy_m     INT,
    floor_no       INT,
    dh_dm          INT,
    battery        INT         NOT NULL,
    node_mode      VARCHAR(16) NOT NULL,
    tags           VARCHAR(200) NOT NULL,
    base_priority  INT         NOT NULL,
    observed_at    BIGINT      NOT NULL,
    last_rssi      INT,
    status         VARCHAR(16) NOT NULL,
    updated_at     BIGINT      NOT NULL
);
