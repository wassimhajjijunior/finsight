package com.finsight.accountservice;

import com.finsight.accountservice.entity.Account;
import com.finsight.accountservice.repository.AccountRepository;
import com.finsight.accountservice.support.IntegrationTest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.client.RestTestClient;

import java.time.LocalDateTime;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/** transaction-service relies on these answers before it accepts a transaction. */
@IntegrationTest
class AccountOwnershipTest {

    private record AccountView(UUID id, LocalDateTime createdAt) {
    }

    @LocalServerPort
    private int port;

    @Autowired
    private AccountRepository accounts;

    private final UUID owner = UUID.randomUUID();
    private final UUID stranger = UUID.randomUUID();
    private RestTestClient client;
    private UUID accountId;

    @BeforeEach
    void ownerHasOneAccount() {
        client = RestTestClient.bindToServer().baseUrl("http://localhost:" + port).build();
        AccountView created = client.post().uri("/accounts")
                .header("X-User-Id", owner.toString())
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("name", "Main", "type", "CHECKING", "currency", "usd"))
                .exchange().expectStatus().isCreated()
                .expectBody(AccountView.class).returnResult().getResponseBody();
        assertThat(created.createdAt()).isNotNull();
        accountId = created.id();
    }

    @Test
    void ownerSeesTheAccount() {
        get("/accounts/" + accountId, owner).expectStatus().isOk()
                .expectBody()
                .jsonPath("$.currency").isEqualTo("USD")
                .jsonPath("$.balance").isEqualTo(0);
        get("/accounts/" + accountId + "/active", owner).expectStatus().isOk();
    }

    @Test
    void anotherUserGets404AndAnEmptyList() {
        get("/accounts/" + accountId, stranger).expectStatus().isNotFound();
        get("/accounts/" + accountId + "/active", stranger).expectStatus().isNotFound();
        get("/accounts", stranger).expectStatus().isOk()
                .expectBody().jsonPath("$.length()").isEqualTo(0);
    }

    @Test
    void frozenAccountIsNotActive() {
        Account account = accounts.findById(accountId).orElseThrow();
        account.setStatus(Account.AccountStatus.FROZEN);
        accounts.save(account);

        get("/accounts/" + accountId, owner).expectStatus().isOk();
        get("/accounts/" + accountId + "/active", owner).expectStatus().isNotFound();
    }

    private RestTestClient.ResponseSpec get(String path, UUID userId) {
        return client.get().uri(path).header("X-User-Id", userId.toString()).exchange();
    }
}
