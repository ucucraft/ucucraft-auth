package net.ucucraft.auth;

import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import net.ucucraft.auth.api.AuthApi;

/** {@link AuthApi} over the account store. Reads only; the store's map is safe off the main thread. */
final class Api implements AuthApi {
    private final Accounts accounts;

    Api(Accounts accounts) {
        this.accounts = accounts;
    }

    @Override
    public List<Linked> accountsOf(long telegramUserId) {
        return accounts.byTelegram(telegramUserId).stream()
            .sorted(Comparator.comparingLong(a -> a.registeredAt))
            .map(a -> new Linked(a.uuid, a.name))
            .toList();
    }

    @Override
    public Long telegramOf(UUID player) {
        Account a = accounts.get(player);
        return a == null ? null : a.telegram;
    }
}
