package com.banking.transactionservice.repository;

import java.util.List;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import com.banking.transactionservice.entity.Transaction;

public interface TransactionRepository extends JpaRepository<Transaction, String> {

    /**
     * the history of an account, newest first: every transfer it sent (whatever its status, so the
     * customer sees pending, flagged and refunded ones) and every transfer it received that completed
     * (money that only might arrive, or was refunded to the sender, is not shown to the receiver)
     */
    @Query("""
            select t from Transaction t
            where t.senderAccountNumber = :accountNumber
               or (t.receiverAccountNumber = :accountNumber
                   and t.status = com.banking.transactionservice.entity.TransactionStatus.COMPLETED)
            order by t.createdAt desc""")
    List<Transaction> findHistory(@Param("accountNumber") String accountNumber);
}
