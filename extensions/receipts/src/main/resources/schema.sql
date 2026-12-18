CREATE TABLE cocoheart_receipts (
    space_id VARBINARY(128) NOT NULL,
    request_id CHAR(36) NOT NULL,
    actor CHAR(36) NOT NULL,
    amount BIGINT NOT NULL,
    PRIMARY KEY (space_id, request_id)
)
