CREATE TABLE IF NOT EXISTS sys_user (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    username VARCHAR(64) NOT NULL UNIQUE,
    password VARCHAR(100) NOT NULL,
    nickname VARCHAR(64) NOT NULL,
    phone VARCHAR(32) NOT NULL DEFAULT '',
    email VARCHAR(254) NOT NULL DEFAULT '',
    status TINYINT NOT NULL DEFAULT 1,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS sys_role (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    role_name VARCHAR(64) NOT NULL,
    role_code VARCHAR(32) NOT NULL UNIQUE,
    create_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP,
    update_time DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS sys_user_role (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    role_id BIGINT NOT NULL,
    UNIQUE KEY uk_user_role (user_id, role_id),
    FOREIGN KEY (user_id) REFERENCES sys_user(id),
    FOREIGN KEY (role_id) REFERENCES sys_role(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS practice_unit (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    name VARCHAR(80) NOT NULL,
    description VARCHAR(255) NOT NULL,
    sort_order INT NOT NULL
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS practice_word (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    unit_id BIGINT NOT NULL,
    spelling VARCHAR(64) NOT NULL,
    meaning VARCHAR(160) NOT NULL,
    prompt VARCHAR(255) NOT NULL,
    knowledge_code VARCHAR(32) NOT NULL,
    sort_order INT NOT NULL,
    enabled BOOLEAN NOT NULL DEFAULT TRUE,
    UNIQUE KEY uk_unit_spelling (unit_id, spelling),
    INDEX idx_unit_order (unit_id, sort_order),
    FOREIGN KEY (unit_id) REFERENCES practice_unit(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS practice_session (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    unit_id BIGINT NOT NULL,
    unit_name VARCHAR(80) NOT NULL,
    status VARCHAR(16) NOT NULL DEFAULT 'IN_PROGRESS',
    created_at DATETIME(3) NOT NULL,
    completed_at DATETIME(3),
    source_session_id BIGINT UNIQUE,
    lesson_id BIGINT NULL,
    textbook_label VARCHAR(200) NULL,
    answer_mode VARCHAR(16) NULL,
    INDEX idx_user_status_date (user_id, status, created_at),
    FOREIGN KEY (user_id) REFERENCES sys_user(id),
    FOREIGN KEY (unit_id) REFERENCES practice_unit(id),
    FOREIGN KEY (source_session_id) REFERENCES practice_session(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS practice_item (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    session_id BIGINT NOT NULL,
    word_id BIGINT NOT NULL,
    position INT NOT NULL,
    prompt VARCHAR(420) NOT NULL,
    expected_spelling VARCHAR(64) NOT NULL,
    knowledge_code VARCHAR(32) NOT NULL,
    opened_at DATETIME(3),
    submitted_answer VARCHAR(128),
    correct BOOLEAN,
    answered_at DATETIME(3),
    elapsed_ms BIGINT,
    asr_text VARCHAR(255),
    source VARCHAR(16) NOT NULL DEFAULT 'WEB',
    repeat_count INT NOT NULL DEFAULT 0,
    pause_ms BIGINT,
    response_ms BIGINT,
    error_cause VARCHAR(32),
    error_rule VARCHAR(40),
    error_hint VARCHAR(255),
    near_miss DOUBLE,
    UNIQUE KEY uk_session_position (session_id, position),
    FOREIGN KEY (session_id) REFERENCES practice_session(id),
    FOREIGN KEY (word_id) REFERENCES practice_word(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS practice_knowledge (
    code VARCHAR(32) PRIMARY KEY,
    name VARCHAR(80) NOT NULL,
    description VARCHAR(500) NOT NULL,
    error_notes VARCHAR(500) NOT NULL DEFAULT '',
    enabled BOOLEAN NOT NULL DEFAULT TRUE
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS practice_event (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    session_key VARCHAR(80) NOT NULL,
    event_type VARCHAR(40) NOT NULL,
    occurred_at DATETIME(3),
    source VARCHAR(16) NOT NULL DEFAULT 'DEVICE',
    payload TEXT NOT NULL,
    created_at DATETIME(3) NOT NULL,
    INDEX idx_event_user_time (user_id, created_at),
    INDEX idx_event_session (user_id, session_key),
    FOREIGN KEY (user_id) REFERENCES sys_user(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS device_binding (
    device_id VARCHAR(128) PRIMARY KEY,
    user_id BIGINT NOT NULL,
    bound_at DATETIME(3) NOT NULL,
    UNIQUE KEY uk_device_binding_user (user_id),
    FOREIGN KEY (user_id) REFERENCES sys_user(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS textbook_subject (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    code VARCHAR(32) NOT NULL UNIQUE,
    name VARCHAR(40) NOT NULL,
    sort_order INT NOT NULL
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS textbook_edition (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    subject_id BIGINT NOT NULL,
    code VARCHAR(64) NOT NULL UNIQUE,
    name VARCHAR(80) NOT NULL,
    sort_order INT NOT NULL,
    FOREIGN KEY (subject_id) REFERENCES textbook_subject(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS textbook_volume (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    edition_id BIGINT NOT NULL,
    grade INT NOT NULL,
    term VARCHAR(8) NOT NULL,
    title VARCHAR(80) NOT NULL,
    sort_order INT NOT NULL,
    verified BOOLEAN NOT NULL DEFAULT FALSE,
    UNIQUE KEY uk_edition_grade_term (edition_id, grade, term),
    FOREIGN KEY (edition_id) REFERENCES textbook_edition(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS textbook_lesson (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    volume_id BIGINT NOT NULL,
    code VARCHAR(32) NOT NULL,
    title VARCHAR(120) NOT NULL,
    sort_order INT NOT NULL,
    verified BOOLEAN NOT NULL DEFAULT FALSE,
    source_note VARCHAR(255) NOT NULL DEFAULT '',
    UNIQUE KEY uk_volume_lesson (volume_id, code),
    FOREIGN KEY (volume_id) REFERENCES textbook_volume(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS textbook_word (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    lesson_id BIGINT NOT NULL,
    word VARCHAR(64) NOT NULL,
    meaning VARCHAR(160) NOT NULL DEFAULT '',
    sort_order INT NOT NULL,
    verified BOOLEAN NOT NULL DEFAULT FALSE,
    INDEX idx_lesson_word (lesson_id, sort_order),
    FOREIGN KEY (lesson_id) REFERENCES textbook_lesson(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS lesson_task (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    user_id BIGINT NOT NULL,
    device_id VARCHAR(128) NOT NULL,
    lesson_id BIGINT NOT NULL,
    session_id BIGINT NULL,
    subject_code VARCHAR(32) NOT NULL,
    mode VARCHAR(16) NOT NULL,
    status VARCHAR(16) NOT NULL,
    current_index INT NOT NULL DEFAULT 0,
    played_count INT NOT NULL DEFAULT 0,
    command VARCHAR(16) NOT NULL DEFAULT 'NONE',
    textbook_label VARCHAR(200) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    started_at DATETIME(3) NULL,
    finished_at DATETIME(3) NULL,
    INDEX idx_lesson_task_device (device_id, status),
    INDEX idx_lesson_task_user (user_id, created_at),
    FOREIGN KEY (user_id) REFERENCES sys_user(id),
    FOREIGN KEY (lesson_id) REFERENCES textbook_lesson(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS grading_sheet (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    task_id BIGINT NOT NULL UNIQUE,
    session_id BIGINT NULL,
    user_id BIGINT NOT NULL,
    lesson_id BIGINT NOT NULL,
    status VARCHAR(24) NOT NULL DEFAULT 'AWAITING_PHOTO',
    score DECIMAL(5,1) NULL,
    comment VARCHAR(200) NULL,
    graded_at DATETIME(3) NULL,
    created_at DATETIME(3) NOT NULL,
    FOREIGN KEY (user_id) REFERENCES sys_user(id),
    FOREIGN KEY (lesson_id) REFERENCES textbook_lesson(id),
    FOREIGN KEY (task_id) REFERENCES lesson_task(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS grading_word (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    sheet_id BIGINT NOT NULL,
    position INT NOT NULL,
    expected_text VARCHAR(64) NOT NULL,
    recognized VARCHAR(128) NOT NULL,
    correct BOOLEAN NOT NULL,
    detail VARCHAR(255) NOT NULL DEFAULT '',
    manual BOOLEAN NOT NULL DEFAULT FALSE,
    item_id BIGINT NULL,
    UNIQUE KEY uk_sheet_position (sheet_id, position),
    FOREIGN KEY (sheet_id) REFERENCES grading_sheet(id)
) CHARACTER SET utf8mb4;

CREATE TABLE IF NOT EXISTS grading_photo (
    id BIGINT PRIMARY KEY AUTO_INCREMENT,
    sheet_id BIGINT NOT NULL,
    stored_name VARCHAR(80) NOT NULL,
    content_type VARCHAR(40) NOT NULL,
    created_at DATETIME(3) NOT NULL,
    FOREIGN KEY (sheet_id) REFERENCES grading_sheet(id)
) CHARACTER SET utf8mb4;
