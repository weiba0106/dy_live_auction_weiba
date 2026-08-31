package com.dy.liveauction.api.auth;

import com.dy.liveauction.common.enums.UserRole;
import com.dy.liveauction.service.auth.JwtUtils;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import javax.servlet.FilterChain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

class JwtAuthFilterTest {

    private final JwtUtils jwtUtils = new JwtUtils();
    private final JwtAuthFilter filter = new JwtAuthFilter(jwtUtils);

    @Test
    void anonymousAuctionGetRemainsPublic() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/auction/7");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        assertThat(request.getAttribute("userId")).isNull();
    }

    @Test
    void authenticatedAuctionGetInjectsIdentityInsteadOfDroppingOptionalAuthentication() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/auction/7");
        request.addHeader("Authorization", "Bearer " +
                jwtUtils.generateToken(9L, "buyer", UserRole.USER.getCode()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        assertThat(request.getAttribute("userId")).isEqualTo(9L);
        assertThat(request.getAttribute("role")).isEqualTo(UserRole.USER.getCode());
    }

    @Test
    void invalidBearerOnPublicAuctionGetIsRejectedRatherThanDowngradedToAnonymous() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/auction/7");
        request.addHeader("Authorization", "Bearer invalid");
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(401);
        verify(chain, never()).doFilter(request, response);
    }

    @Test
    void ordinaryUserCannotReachAdminApi() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/admin/auctions");
        request.addHeader("Authorization", "Bearer " +
                jwtUtils.generateToken(9L, "buyer", UserRole.USER.getCode()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(403);
        verify(chain, never()).doFilter(request, response);
    }

    @Test
    void merchantCanReachAdminApiWithInjectedIdentity() throws Exception {
        MockHttpServletRequest request = request("POST", "/api/admin/auction/7/start");
        request.addHeader("Authorization", "Bearer " +
                jwtUtils.generateToken(12L, "merchant", UserRole.MERCHANT.getCode()));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        verify(chain).doFilter(request, response);
        assertThat(request.getAttribute("userId")).isEqualTo(12L);
    }

    @Test
    void unknownRoleCannotReachAdminApi() throws Exception {
        MockHttpServletRequest request = request("GET", "/api/admin/auctions");
        request.addHeader("Authorization", "Bearer " +
                jwtUtils.generateToken(12L, "unknown", 99));
        MockHttpServletResponse response = new MockHttpServletResponse();
        FilterChain chain = mock(FilterChain.class);

        filter.doFilter(request, response, chain);

        assertThat(response.getStatus()).isEqualTo(403);
        verify(chain, never()).doFilter(request, response);
    }

    private MockHttpServletRequest request(String method, String uri) {
        MockHttpServletRequest request = new MockHttpServletRequest(method, uri);
        request.setRequestURI(uri);
        return request;
    }
}
