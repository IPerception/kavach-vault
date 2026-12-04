package com.kavach;

import org.mockito.Mockito;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/** A TransactionTemplate that runs the callback with no real transaction, for plain unit tests. */
public final class TestTransactions {

    public static TransactionTemplate noop() {
        return new TransactionTemplate(Mockito.mock(PlatformTransactionManager.class));
    }

    private TestTransactions() {}
}
