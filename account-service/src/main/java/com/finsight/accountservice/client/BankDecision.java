package com.finsight.accountservice.client;

public record BankDecision(Status status, String reason) {

    public enum Status { ACCEPTED, REFUSED }
}
