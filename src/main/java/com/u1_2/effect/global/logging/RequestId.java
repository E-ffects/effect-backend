package com.u1_2.effect.global.logging;

import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/**
 * 요청 하나를 프론트 → backend → AI 로그에서 같은 값으로 찾기 위한 요청 ID.
 * 로그(MDC 키 request_id)와 헤더 X-Request-ID에 같은 값을 씀
 */
public final class RequestId {

    public static final String HEADER = "X-Request-ID";
    public static final String MDC_KEY = "request_id";

    // 로그에 그대로 들어가므로 줄바꿈·따옴표 같은 문자는 받지 않음
    private static final Pattern VALID = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    private RequestId() {
    }

    /** 받은 값이 형식에 맞으면 그대로, 없거나 맞지 않으면 새로 만듦 */
    public static String acceptOrCreate(String incoming) {
        if (incoming != null && VALID.matcher(incoming).matches()) {
            return incoming;
        }
        return UUID.randomUUID().toString().replace("-", "");
    }

    public static String current() {
        return MDC.get(MDC_KEY);
    }

    /** 다른 스레드에서 실행할 작업에 지금의 MDC(요청 ID 등)를 넘김 */
    public static Runnable carry(Runnable task) {
        Map<String, String> context = MDC.getCopyOfContextMap();
        return () -> {
            Map<String, String> previous = MDC.getCopyOfContextMap();
            if (context == null) {
                MDC.clear();
            } else {
                MDC.setContextMap(context);
            }
            try {
                task.run();
            } finally {
                if (previous == null) {
                    MDC.clear();
                } else {
                    MDC.setContextMap(previous);
                }
            }
        };
    }
}
