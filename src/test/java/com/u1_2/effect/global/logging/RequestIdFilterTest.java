package com.u1_2.effect.global.logging;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

class RequestIdFilterTest {

    private final RequestIdFilter filter = new RequestIdFilter();

    @Test
    void 받은_요청_ID를_로그와_응답_헤더에_쓰고_끝나면_지운다() throws Exception {
        var request = new MockHttpServletRequest("GET", "/api/rmas");
        request.addHeader(RequestId.HEADER, "ingress-req-1");
        var response = new MockHttpServletResponse();
        var during = new AtomicReference<String>();

        filter.doFilter(request, response, new MockFilterChain() {
            @Override
            public void doFilter(ServletRequest req, ServletResponse res) {
                during.set(RequestId.current());
            }
        });

        assertThat(during.get()).isEqualTo("ingress-req-1");
        assertThat(response.getHeader(RequestId.HEADER)).isEqualTo("ingress-req-1");
        assertThat(RequestId.current()).isNull();
    }

    @Test
    void 요청_ID가_없으면_새로_만들어_돌려준다() throws Exception {
        var response = new MockHttpServletResponse();

        filter.doFilter(new MockHttpServletRequest("GET", "/api/rmas"), response, new MockFilterChain());

        assertThat(response.getHeader(RequestId.HEADER)).matches("[0-9a-f]{32}");
    }
}
