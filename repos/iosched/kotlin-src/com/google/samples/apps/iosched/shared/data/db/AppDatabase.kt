// STUB (not upstream): the app's Room database without its RoomDatabase supertype and its Android
// builder. ConferenceDataRepository only calls the three DAO getters; the tests pass in-memory DAOs.
package com.google.samples.apps.iosched.shared.data.db

abstract class AppDatabase {
    abstract fun sessionFtsDao(): SessionFtsDao
    abstract fun speakerFtsDao(): SpeakerFtsDao
    abstract fun codelabFtsDao(): CodelabFtsDao
}
