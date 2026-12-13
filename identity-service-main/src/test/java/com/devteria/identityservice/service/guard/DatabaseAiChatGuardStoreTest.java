package com.devteria.identityservice.service.guard;

import com.devteria.identityservice.entity.ChatMessage;
import com.devteria.identityservice.entity.ChatSession;
import com.devteria.identityservice.entity.User;
import com.devteria.identityservice.enums.AiPersona;
import com.devteria.identityservice.enums.MessageSender;
import com.devteria.identityservice.enums.MessageStatus;
import com.devteria.identityservice.repository.ChatMessageRepository;
import com.devteria.identityservice.repository.ChatSessionRepository;
import com.devteria.identityservice.repository.UserRepository;
import com.devteria.identityservice.service.AiChatGuardService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Kiểm thử guard lưu trong DB (H2 chế độ MySQL): khóa stream có hạn và đếm quota theo tin nhắn đã lưu.
 */
@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@TestPropertySource(locations = "/test.properties",
        properties = "spring.datasource.url=jdbc:h2:mem:guarddb;MODE=MYSQL;NON_KEYWORDS=USER,VALUE")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
class DatabaseAiChatGuardStoreTest {

    @Autowired
    private ChatMessageRepository chatMessageRepository;

    @Autowired
    private ChatSessionRepository chatSessionRepository;

    @Autowired
    private UserRepository userRepository;

    private DatabaseAiChatGuardStore store;
    private User user;
    private ChatSession session;

    @BeforeEach
    void setUp() {
        chatMessageRepository.deleteAll();
        chatSessionRepository.deleteAll();
        userRepository.deleteAll();

        user = userRepository.save(User.builder()
                .username("guard_user")
                .password("encoded")
                .firstName("Guard")
                .lastName("User")
                .build());
        session = chatSessionRepository.save(ChatSession.builder()
                .user(user)
                .title("Guard session")
                .persona(AiPersona.GENZ_DJ)
                .build());
        store = new DatabaseAiChatGuardStore(chatMessageRepository, chatSessionRepository);
    }

    private void saveMessage(MessageSender sender, LocalDateTime createdAt) {
        ChatMessage message = ChatMessage.builder()
                .session(session)
                .sender(sender)
                .status(MessageStatus.COMPLETE)
                .content("tin nhắn")
                .build();
        message.setCreatedAt(createdAt);
        chatMessageRepository.save(message);
    }

    @Test
    @DisplayName("Khóa stream: lấy được 1 lần, lần 2 bị từ chối, nhả ra thì lấy lại được")
    void leaseIsExclusiveUntilReleased() {
        LocalDateTime now = LocalDateTime.now();

        assertThat(store.tryAcquireSessionLease(session.getId(), now, now.plusSeconds(120))).isTrue();
        assertThat(store.isSessionLeased(session.getId(), now)).isTrue();
        assertThat(store.tryAcquireSessionLease(session.getId(), now, now.plusSeconds(120))).isFalse();

        store.releaseSessionLease(session.getId());

        assertThat(store.isSessionLeased(session.getId(), now)).isFalse();
        assertThat(store.tryAcquireSessionLease(session.getId(), now, now.plusSeconds(120))).isTrue();
    }

    @Test
    @DisplayName("Khóa hết hạn (server sập giữa stream) thì phiên tự mở lại")
    void expiredLeaseCanBeTakenOver() {
        LocalDateTime now = LocalDateTime.now();
        assertThat(store.tryAcquireSessionLease(session.getId(), now.minusMinutes(5), now.minusMinutes(3))).isTrue();

        assertThat(store.isSessionLeased(session.getId(), now)).isFalse();
        assertThat(store.tryAcquireSessionLease(session.getId(), now, now.plusSeconds(120))).isTrue();
    }

    @Test
    @DisplayName("Lưu entity session (vd. đổi tiêu đề) không ghi đè khóa đang giữ")
    void savingSessionDoesNotClearLease() {
        LocalDateTime now = LocalDateTime.now();
        assertThat(store.tryAcquireSessionLease(session.getId(), now, now.plusSeconds(120))).isTrue();

        ChatSession loaded = chatSessionRepository.findById(session.getId()).orElseThrow();
        loaded.setTitle("Tiêu đề mới");
        chatSessionRepository.save(loaded);

        assertThat(store.isSessionLeased(session.getId(), now)).isTrue();
    }

    @Test
    @DisplayName("Đếm quota: chỉ tính tin nhắn USER của đúng user, trong khoảng thời gian")
    void countsOnlyUserMessagesSince() {
        LocalDateTime now = LocalDateTime.now();
        saveMessage(MessageSender.USER, now.minusSeconds(10));
        saveMessage(MessageSender.USER, now.minusSeconds(30));
        saveMessage(MessageSender.USER, now.minusMinutes(5));
        saveMessage(MessageSender.AI, now.minusSeconds(5));

        assertThat(store.countUserRequestsSince(user.getId(), now.minusMinutes(1))).isEqualTo(2);
        assertThat(store.countUserRequestsSince(user.getId(), now.minusHours(1))).isEqualTo(3);
        assertThat(store.countUserRequestsSince("user-khac", now.minusHours(1))).isZero();
    }

    @Test
    @DisplayName("AiChatGuardService trên DB: chặn tin nhắn thứ 6 trong 1 phút")
    void guardServiceRateLimitsFromDatabase() {
        AiChatGuardService guard = new AiChatGuardService(store, Clock.systemDefaultZone());
        LocalDateTime now = LocalDateTime.now();
        for (int i = 0; i < AiChatGuardService.MAX_REQUESTS_PER_MINUTE; i++) {
            saveMessage(MessageSender.USER, now.minusSeconds(5 + i));
        }

        org.assertj.core.api.Assertions.assertThatThrownBy(() -> guard.validateAndRecordUserRequest(user.getId()))
                .isInstanceOf(com.devteria.identityservice.exception.AppException.class);
        assertThat(guard.getRemainingDailyQuota(user.getId()))
                .isEqualTo(AiChatGuardService.MAX_REQUESTS_PER_DAY - AiChatGuardService.MAX_REQUESTS_PER_MINUTE);
    }
}
