-- V2: 工单客户满意度评价（CSAT）增量迁移

ALTER TABLE ticket
    ADD COLUMN satisfaction_score   SMALLINT,
    ADD COLUMN satisfaction_comment VARCHAR(500),
    ADD COLUMN rated_time           TIMESTAMPTZ,
    ADD CONSTRAINT chk_ticket_satisfaction_score CHECK (
        satisfaction_score IS NULL OR (satisfaction_score >= 1 AND satisfaction_score <= 5)
    );

COMMENT ON COLUMN ticket.satisfaction_score IS '客户结单满意度评分（1-5 星）';
COMMENT ON COLUMN ticket.satisfaction_comment IS '客户满意度评价留言';
COMMENT ON COLUMN ticket.rated_time IS '客户完成评价时间';
