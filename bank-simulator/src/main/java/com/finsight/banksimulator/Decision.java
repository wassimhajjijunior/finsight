package com.finsight.banksimulator;

public record Decision(Status status, String reason) {

    public enum Status { ACCEPTED, REFUSED }
}
