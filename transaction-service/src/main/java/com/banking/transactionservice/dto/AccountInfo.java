package com.banking.transactionservice.dto;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/** the fields of account-service's AccountResponse that this service needs */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class AccountInfo {
    private String accountNumber;
    private String ownerId;
    private String accountHolderName;
    private String email;
}
