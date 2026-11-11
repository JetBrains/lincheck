#include <stdlib.h>
#include <pthread.h>
#include <stdatomic.h>


atomic_int x = 0;
atomic_int y = 0;

void *thread_x(void *unused)
{
	atomic_fetch_add_explicit(&x, 1, memory_order_seq_cst);
	return NULL;
}

void *thread_y(void *unused)
{
	atomic_fetch_add_explicit(&y, 1, memory_order_seq_cst);
	return NULL;
}

int main()
{
	pthread_t ts[N];
	pthread_t t;

	if(pthread_create(&t, NULL, thread_x, NULL))
		abort();

	for (int i = 0; i < N; i++) {
		if (pthread_create(&ts[i], NULL, thread_y, NULL))
			abort();
	}

	for(int i = 0; i < N; i++) {
		if(pthread_join(ts[i], NULL)) 
			abort();
	}

	atomic_fetch_add_explicit(&x, 1, memory_order_seq_cst);

	return 0;
}
