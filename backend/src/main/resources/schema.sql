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

-- RSSI neighbour graph (SPEC §13.1 links, §14): one row per directed pair, newest observation wins.
CREATE TABLE IF NOT EXISTS mesh_link (
    from_id     VARCHAR(12) NOT NULL,
    to_id       VARCHAR(12) NOT NULL,
    rssi        INT         NOT NULL,
    observed_at BIGINT      NOT NULL,
    from_mode   VARCHAR(16) NOT NULL,
    PRIMARY KEY (from_id, to_id)
);
