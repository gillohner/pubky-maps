package to.pubky.maps.config

/**
 * Marks a function that throws away process-wide state (a loaded lookup table, its lock) so the
 * next test starts clean. App code that called one would drop tables a running search or route
 * still reads, so calling it needs an explicit `@OptIn(TestOnlyReset::class)`, which only tests use.
 */
@RequiresOptIn(
    message = "Resets process-wide state for tests; app code must not call it.",
    level = RequiresOptIn.Level.ERROR,
)
@Retention(AnnotationRetention.BINARY)
@Target(AnnotationTarget.FUNCTION)
annotation class TestOnlyReset
