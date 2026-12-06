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

-- Rescuer phones' own GPS fix (SPEC §13.1 rescuer, §14 map): one row per rescuer, newest upload wins.
CREATE TABLE IF NOT EXISTS rescuer (
    rescuer_id  VARCHAR(12)      PRIMARY KEY,
    lat         DOUBLE PRECISION NOT NULL,
    lon         DOUBLE PRECISION NOT NULL,
    accuracy_m  INT,
    updated_at  BIGINT           NOT NULL
);

-- Profile ciphertext as the record carries it (SPEC §13.1, §13.7): HPKE, opened only in a browser holding the rescuer
-- key. HQ never sees the plaintext. Newest record version wins.
CREATE TABLE IF NOT EXISTS victim_profile (
    node_id        VARCHAR(12)   PRIMARY KEY,
    record_version BIGINT        NOT NULL,
    ciphertext     VARCHAR(1400) NOT NULL
);
