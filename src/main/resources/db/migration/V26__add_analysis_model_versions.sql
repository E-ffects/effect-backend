-- AI 분석 응답 최상위의 model_versions(llm·prompt·rules·cause_ranker)를 분석 실행별로 보관함.
-- 에이전트 버전(prompt, 예: agents-0.6)이 바뀐 전후 결과를 구분하는 근거가 됨. 이전 분석은 값이 없음
ALTER TABLE app.ai_analysis ADD COLUMN model_versions_json JSONB;
