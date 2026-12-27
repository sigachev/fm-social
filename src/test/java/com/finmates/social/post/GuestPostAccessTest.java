package com.finmates.social.post;

import com.finmates.social.common.security.AuthenticatedUser;
import com.finmates.social.config.SecurityConfig;
import com.finmates.social.config.security.JwtAuthConverter;
import com.finmates.social.connections.ConnectionsPermissionService;
import com.finmates.social.moderation.UserBanCheckService;
import com.finmates.social.profile.ProfileInitializationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** Without a token posts can be read, and nothing else about them can be done. */
@WebMvcTest(controllers = PostController.class)
@Import({SecurityConfig.class, AuthenticatedUser.class})
class GuestPostAccessTest {

    @Autowired MockMvc mvc;
    @MockBean PostService posts;
    @MockBean UserBanCheckService bans;
    @MockBean ConnectionsPermissionService permissions;
    @MockBean JwtDecoder jwtDecoder;
    @MockBean JwtAuthConverter jwtAuthConverter;
    @MockBean ProfileInitializationService profileInit;

    @Test
    void guestsCanRead() throws Exception {
        mvc.perform(get("/api/posts/7")).andExpect(status().isOk());
        mvc.perform(get("/api/posts/user/3")).andExpect(status().isOk());
        verify(posts).getPost(7L, null);
        verify(posts).getUserPostsFeed(any(), any(), anyInt(), org.mockito.ArgumentMatchers.isNull());
    }

    @Test
    void guestsCannotWriteOrReadComments() throws Exception {
        String body = "{\"content\":\"hi\"}";
        mvc.perform(request(HttpMethod.POST, "/api/posts").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(request(HttpMethod.PATCH, "/api/posts/7").contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isUnauthorized());
        mvc.perform(request(HttpMethod.DELETE, "/api/posts/7")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/comments/post/7")).andExpect(status().isUnauthorized());
        mvc.perform(get("/api/reactions/post/7")).andExpect(status().isUnauthorized());
    }
}
