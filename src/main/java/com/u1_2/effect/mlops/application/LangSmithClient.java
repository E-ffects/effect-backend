package com.u1_2.effect.mlops.application;

import java.util.UUID;
import tools.jackson.databind.JsonNode;

/** LangSmith REST 호출. 테스트에서는 가짜로 바꿈 */
public interface LangSmithClient {

    /** API 키가 없으면 false. 이때 대기 기록은 그대로 두고 키가 들어오면 보냄 */
    boolean configured();

    /** 같은 ID가 있으면 점수와 코멘트를 덮어씀 */
    void upsertFeedback(UUID feedbackId, String runId, String key, int score, String comment);

    /** 데이터셋이 없으면 만들고 예제를 추가함. 같은 ID가 이미 있으면 성공으로 봄 */
    void addExample(String dataset, UUID exampleId, JsonNode inputs, JsonNode outputs, JsonNode metadata);

    /** 보내지 못함. retryable이면 나중에 다시 보냄(네트워크·429·5xx), 아니면 실패로 끝냄(그 밖의 4xx) */
    class LangSmithException extends RuntimeException {
        private final boolean retryable;

        public LangSmithException(String message, boolean retryable) {
            super(message);
            this.retryable = retryable;
        }

        public boolean retryable() {
            return retryable;
        }
    }
}
