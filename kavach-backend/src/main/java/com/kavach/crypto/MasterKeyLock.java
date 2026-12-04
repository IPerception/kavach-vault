package com.kavach.crypto;

import org.springframework.stereotype.Component;

import java.util.concurrent.locks.Lock;
import java.util.concurrent.locks.ReentrantReadWriteLock;

/**
 * Keeps the master key from being replaced while a value is being wrapped under it.
 *
 * Anything that fetches the session key and then persists data wrapped by it (document
 * upload / rename, credential create / update) holds the READ lock from the key fetch until
 * the row is committed. {@code AuthService.changePassword} holds the WRITE lock for its whole
 * run, so it waits for those operations and they never write a DEK under the old key after
 * the re-wrap pass has run.
 *
 * Lock ordering (the Hikari pool has one connection): take this lock BEFORE a transaction or
 * database connection is acquired, never while holding one. A reader that holds the only
 * connection while waiting for a writer that waits for that connection would deadlock.
 */
@Component
public class MasterKeyLock {

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    public Lock readLock() {
        return lock.readLock();
    }

    public Lock writeLock() {
        return lock.writeLock();
    }
}
