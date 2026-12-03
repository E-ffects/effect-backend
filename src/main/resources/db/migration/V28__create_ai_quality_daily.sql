-- AI 운영 품질 일별 집계 (MLOps). AI 결과와 사람 판정을 비교한 건수를 날짜·출처·원인 모델 버전별로 쌓음.
-- 비율은 읽는 쪽(주간 리포트, Grafana)이 hits / total로 계산함. 집계 작업이 매번 전체를 다시 계산해 덮어씀.
CREATE TABLE app.ai_quality_daily (
    day          DATE        NOT NULL,                 -- 서울 날짜. 판정은 판정일, 과거 비교·실패율은 분석 완료일
    source       TEXT        NOT NULL CHECK (source IN ('DECISION', 'HISTORY', 'ALL')),
    cause_ranker TEXT        NOT NULL,                 -- ai_analysis.model_versions_json.cause_ranker, 없으면 none
    metric       TEXT        NOT NULL,
    hits         INTEGER     NOT NULL CHECK (hits >= 0),
    total        INTEGER     NOT NULL CHECK (total >= hits),
    computed_at  TIMESTAMPTZ NOT NULL,
    PRIMARY KEY (day, source, cause_ranker, metric)
);

-- 원인 판정 화면이 미리 골라 둔 AI 1순위를 바꾸지 않고 승인했는지. 기존 판정은 알 수 없어 NULL
ALTER TABLE app.cause_decision ADD COLUMN kept_default BOOLEAN;
