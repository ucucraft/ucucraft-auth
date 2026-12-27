package net.ucucraft.auth.velocity;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GuestChatTest {
    @Test
    void passwordsAreHeldBack() {
        for (String s : List.of("qwerty12345", "/register qwerty12345 qwerty12345", "register hunter hunter", "login моясобака", "hunterhunter", "hunter hunter",
            "мій пароль: собака", "я пишу qwerty12 і нічого", "12345678", "p@ssw0rd!", "ну ось sobaka_7 і все", "reg abc abc"))
            assertTrue(GuestChat.secret(s), s);
    }

    @Test
    void talkIsShown() {
        for (String s : List.of("привіт", "не можу зайти", "допоможіть будь ласка", "help me pls", "як зареєструватися?", "що писати в телеграм боті?", "ку", "сервер на 26.4.1?", "п'ятниця, об'єднання", "лол)))"))
            assertFalse(GuestChat.secret(s), s);
    }

    @Test
    void oneMessageAtATime() {
        var chat = new GuestChat();
        UUID a = UUID.randomUUID();
        assertEquals(GuestChat.Verdict.SHOW, chat.check(a, "привіт", 10_000));
        assertEquals(GuestChat.Verdict.TOO_FAST, chat.check(a, "привіт", 10_500));
        assertEquals(GuestChat.Verdict.SHOW, chat.check(UUID.randomUUID(), "привіт", 10_500));
        assertEquals(GuestChat.Verdict.SHOW, chat.check(a, "ау", 12_000));
    }
}
