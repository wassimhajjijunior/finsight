package com.finsight.accountservice.service;

import com.finsight.accountservice.dto.CreateTransferRequest;
import com.finsight.accountservice.dto.TransferResponse;
import com.finsight.accountservice.entity.Account;
import com.finsight.accountservice.entity.Transfer;
import com.finsight.accountservice.repository.AccountRepository;
import com.finsight.accountservice.repository.TransferRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Slf4j
@Service
@RequiredArgsConstructor
public class TransferService {

    private final AccountRepository accountRepository;
    private final TransferRepository transferRepository;

    /**
     * Move money between two accounts of one user.
     *
     * Both accounts are in this database, so one transaction is enough: the two
     * balances and the transfer are saved together, or not at all.
     */
    @Transactional
    public TransferResponse transfer(UUID userId, UUID fromId, UUID idempotencyKey,
                                     CreateTransferRequest request) {
        UUID toId = request.toAccountId();
        BigDecimal amount = request.amount();

        if (fromId.equals(toId)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "The two accounts must be different");
        }

        // From here on, other transfers that use one of these accounts wait
        List<Account> accounts = accountRepository.findAllForUpdate(List.of(fromId, toId), userId);
        Account from = find(accounts, fromId);
        Account to = find(accounts, toId);

        // Looked up after locking, so a simultaneous copy of this request is already visible
        Optional<Transfer> previous =
                transferRepository.findByUserIdAndIdempotencyKey(userId, idempotencyKey);
        if (previous.isPresent()) {
            return replay(previous.get(), fromId, toId, amount);
        }

        checkAllowed(from, to, amount);

        from.setBalance(from.getBalance().subtract(amount));
        to.setBalance(to.getBalance().add(amount));
        // Flushed now, because createdAt is only set when the row is written
        Transfer transfer = transferRepository.saveAndFlush(Transfer.builder()
                .userId(userId).fromAccountId(fromId).toAccountId(toId)
                .amount(amount).currency(from.getCurrency())
                .idempotencyKey(idempotencyKey)
                .build());

        log.info("Transfer completed: transferId={} from={} to={}",
                transfer.getId(), fromId, toId);
        return TransferResponse.from(transfer);
    }

    private Account find(List<Account> accounts, UUID id) {
        return accounts.stream()
                .filter(account -> account.getId().equals(id))
                .findFirst()
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND, "Account not found"));
    }

    private TransferResponse replay(Transfer previous, UUID fromId, UUID toId, BigDecimal amount) {
        boolean sameRequest = previous.getFromAccountId().equals(fromId)
                && previous.getToAccountId().equals(toId)
                && previous.getAmount().compareTo(amount) == 0;
        if (!sameRequest) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "This Idempotency-Key was already used for another transfer");
        }
        return TransferResponse.from(previous);
    }

    private void checkAllowed(Account from, Account to, BigDecimal amount) {
        if (!from.getCurrency().equals(to.getCurrency())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Both accounts must use the same currency");
        }
        if (from.getStatus() != Account.AccountStatus.ACTIVE
                || to.getStatus() != Account.AccountStatus.ACTIVE) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Both accounts must be active");
        }
        if (from.getBalance().compareTo(amount) < 0) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "Insufficient funds");
        }
    }
}
