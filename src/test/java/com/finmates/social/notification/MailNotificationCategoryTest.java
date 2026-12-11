package com.finmates.social.notification;

import com.finmates.social.notification.push.PushService;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowCallbackHandler;
import org.springframework.web.reactive.function.client.WebClient;

import java.sql.ResultSet;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** New email in a user's @finmates.com inbox (MAIL_NEW, posted by fm-mail) has its own settings row, "Mail". */
class MailNotificationCategoryTest {

    JdbcTemplate jdbc = mock(JdbcTemplate.class);
    NotificationDelivery delivery = new NotificationDelivery(jdbc, mock(PushService.class), mock(WebClient.class));

    @Test
    void mailNewBelongsToMail() {
        assertThat(NotificationService.categoryOf("MAIL_NEW", false)).isEqualTo("MAIL");
        assertThat(NotificationService.categoryOf("MAIL_NEW", true)).isEqualTo("MAIL");
        assertThat(NotificationService.knownType("MAIL_NEW")).isTrue();
    }

    @Test
    void mailComesRightAfterMessages() {
        List<String> order = NotificationDelivery.ORDER;
        assertThat(order.indexOf("MAIL")).isEqualTo(order.indexOf("MESSAGES") + 1);
    }

    @Test
    void mailIsOnInTheBellAndPushByDefaultAndNeverEmail() {
        NotificationDelivery.Channels c = delivery.channels(7L).get("MAIL");
        assertThat(c).isEqualTo(new NotificationDelivery.Channels(true, true, false));
        assertThat(NotificationDelivery.emailAllowed("MAIL")).isFalse();
        assertThat(NotificationDelivery.emailAllowed("MESSAGES")).isTrue();
    }

    @Test
    void anOldEmailChoiceForMailIsIgnored() throws Exception {
        ResultSet rs = mock(ResultSet.class);
        when(rs.getString(1)).thenReturn("MAIL");
        when(rs.getBoolean(2)).thenReturn(true);
        when(rs.getObject(3)).thenReturn(Boolean.TRUE);
        when(rs.getObject(4)).thenReturn(Boolean.TRUE);
        doAnswer(inv -> { ((RowCallbackHandler) inv.getArgument(1)).processRow(rs); return null; })
                .when(jdbc).query(startsWith("SELECT category, enabled, push, email FROM notification_settings WHERE user_id = ?"),
                        any(RowCallbackHandler.class), eq(7L));
        assertThat(delivery.channels(7L).get("MAIL").email()).isFalse();
    }

    @Test
    void turningOnEmailForMailStoresNoEmailChoice() {
        delivery.updateChannels(7L, Map.of("MAIL", Map.of("inApp", true, "email", true)));
        // INSERT args: userId, category, inApp, push, email, then the same three for the update.
        verify(jdbc).update(contains("INSERT INTO notification_settings"),
                eq(7L), eq("MAIL"), eq(true), isNull(), eq(false), eq(true), isNull(), eq(false));
    }

    @Test
    void theSameForTheMailNewAction() {
        when(jdbc.queryForList(anyString(), eq(Integer.class), any(), any())).thenReturn(List.of());
        delivery.updateChannels(7L, Map.of("T:MAIL_NEW", Map.of("email", true)));
        verify(jdbc).update(contains("INSERT INTO notification_settings"),
                eq(7L), eq("T:MAIL_NEW"), eq(true), eq(true), eq(false), eq(true), eq(true), eq(false));
    }
}
