# Python copy of the hash functions of bookkeeper-server 4.18.2 util.collections maps,
# used to pick keys that collide / land in chosen buckets for a single-section map.
M = 0xc6a4a7935bd1e995
MASK = (1 << 64) - 1

def s64(x):
    x &= MASK
    return x - (1 << 64) if x >> 63 else x

def hash_long(key):            # ConcurrentLong*Map/Set.hash(long)
    h = s64(key * M)
    h = s64(h ^ ((h & MASK) >> 47))
    return s64(h * M)

def hash_obj(int_hash):        # ConcurrentOpenHashMap/Set.hash(K) with K = Integer
    return hash_long(int_hash)  # key.hashCode() * HashMixer: int widened to long

def slot(h, cap):              # slot index (not table index) for capacity cap
    return (h & 0xffffffff) & (cap - 1)

if __name__ == "__main__":
    for k in range(0, 12):
        h = hash_long(k)
        print(k, [slot(h, c) for c in (1, 2, 4, 8, 16)])
