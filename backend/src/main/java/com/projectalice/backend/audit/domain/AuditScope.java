package com.projectalice.backend.audit.domain;

/** Audit stream partition. Missing scope on a stored legacy row is interpreted as USER only by the mapper. */
public enum AuditScope { USER, SYSTEM }
