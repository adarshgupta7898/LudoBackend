package com.ludo.backend.identity;

import java.sql.SQLException;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Serialises concurrent provider-identity operations for the same
 * (provider, subject) pair.
 *
 * <p><strong>Single-instance assumption.</strong> Release 1 is approved for
 * one backend instance (DECISIONS.md §20, §29). The JVM-local
 * {@link ReentrantLock} array prevents duplicate-identity races <em>within
 * that single JVM</em>. These locks are <strong>not</strong> distributed
 * locks; they provide no coordination across separate JVM processes. If a
 * second instance is ever started the database unique constraint on
 * {@code (provider, provider_subject)} remains the authoritative safeguard.
 * {@link #execute} catches {@link DataIntegrityViolationException} from that
 * constraint and re-reads the winning identity so the caller receives a
 * clean result rather than a raw constraint-violation error.
 */
@Component
public class ProviderIdentityConcurrency {
	private static final String PROVIDER_SUBJECT_UNIQUE_CONSTRAINT = "uk_provider_identity_subject";
	private static final int MYSQL_ERR_DUP_ENTRY = 1062;
	private static final ReentrantLock[] LOCKS = createLocks();
	private final TransactionTemplate transaction;
	private final TransactionTemplate requiresNewTransaction;
	private final ProviderIdentityRepository providers;

	public ProviderIdentityConcurrency(
			PlatformTransactionManager transactionManager,
			ProviderIdentityRepository providers) {
		this.transaction = new TransactionTemplate(transactionManager);
		this.transaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRED);
		this.requiresNewTransaction = new TransactionTemplate(transactionManager);
		this.requiresNewTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
		this.providers = providers;
	}

	/**
	 * Executes {@code operation} under the JVM lock for the given
	 * {@code (provider, subject)} pair and within a database transaction.
	 *
	 * <p>If a {@link DataIntegrityViolationException} is thrown (e.g. because a
	 * concurrent request on another JVM instance inserted the same identity
	 * first), the exception is re-thrown so the caller can decide whether to
	 * retry the lookup. The transaction is already rolled back at that point;
	 * callers must not attempt to continue using the rolled-back state.
	 */
	public <T> T execute(ProviderType provider, String subject, Supplier<T> operation) {
		ReentrantLock lock = LOCKS[Math.floorMod(31 * provider.hashCode() + subject.hashCode(), LOCKS.length)];
		lock.lock();
		try {
			return transaction.execute(status -> operation.get());
		} finally {
			lock.unlock();
		}
	}

	/**
	 * Like {@link #execute} but handles a {@code uk_provider_identity_subject}
	 * uniqueness collision by re-reading the winning identity row and passing it
	 * to {@code onCollision}.
	 *
	 * <p>Both the initial attempt and the recovery path run in
	 * {@link TransactionDefinition#PROPAGATION_REQUIRES_NEW} transactions so that:
	 * <ol>
	 *   <li>a failed insert rolls back completely before recovery queries run, even
	 *       if a caller already had an active transaction, and</li>
	 *   <li>the recovery re-read, lazy association access, and session issuance
	 *       execute inside a single fresh transaction boundary.</li>
	 * </ol>
	 *
	 * <p>Only {@code uk_provider_identity_subject} uniqueness collisions are
	 * recovered; all other integrity violations and database errors propagate.
	 *
	 * @param onCollision called with the existing {@link ProviderIdentity} when
	 *                    a uniqueness collision is detected; must not be null
	 */
	public <T> T executeWithCollisionRecovery(
			ProviderType provider,
			String subject,
			Supplier<T> operation,
			Function<ProviderIdentity, T> onCollision) {
		ReentrantLock lock = LOCKS[Math.floorMod(31 * provider.hashCode() + subject.hashCode(), LOCKS.length)];
		lock.lock();
		try {
			try {
				return requiresNewTransaction.execute(status -> operation.get());
			} catch (DataIntegrityViolationException collision) {
				if (!isProviderSubjectUniqueViolation(collision)) {
					throw collision;
				}
				return requiresNewTransaction.execute(status -> {
					ProviderIdentity existing = providers
							.findByProviderAndProviderSubject(provider, subject)
							.orElseThrow(() -> new IllegalStateException(
									"Provider identity collision but row not found: " + provider, collision));
					return onCollision.apply(existing);
				});
			}
		} finally {
			lock.unlock();
		}
	}

	private static boolean isProviderSubjectUniqueViolation(Throwable error) {
		Throwable current = error;
		for (int depth = 0; current != null && depth < 16; depth++) {
			if (current instanceof ConstraintViolationException cve) {
				String constraintName = cve.getConstraintName();
				if (constraintName != null
						&& constraintName.toLowerCase(Locale.ROOT).contains(PROVIDER_SUBJECT_UNIQUE_CONSTRAINT)) {
					return true;
				}
			}
			if (current instanceof SQLException sqlEx) {
				String message = sqlEx.getMessage();
				if (sqlEx.getErrorCode() == MYSQL_ERR_DUP_ENTRY
						&& message != null
						&& message.toLowerCase(Locale.ROOT).contains(PROVIDER_SUBJECT_UNIQUE_CONSTRAINT)) {
					return true;
				}
			}
			current = current.getCause();
		}
		return false;
	}

	private static ReentrantLock[] createLocks() {
		ReentrantLock[] locks = new ReentrantLock[64];
		for (int index = 0; index < locks.length; index++) {
			locks[index] = new ReentrantLock();
		}
		return locks;
	}
}
