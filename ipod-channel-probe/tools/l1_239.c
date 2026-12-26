/* L1-239: prove whether constructor executes by deliberately crashing */
__attribute__((constructor)) void init(void) {
    volatile int* p = (volatile int*)0;
    *p = 0xdead;   /* SIGSEGV if constructor runs */
}
