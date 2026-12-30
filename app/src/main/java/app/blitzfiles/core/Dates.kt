package app.blitzfiles.core

import android.text.format.DateFormat.getBestDateTimePattern
import java.text.DateFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/** Dates as the app writes them: without the year if it is this one. Each thread needs its own. */
class Dates {
    private val long = DateFormat.getDateInstance(DateFormat.MEDIUM)
    private val short by lazy(LazyThreadSafetyMode.NONE) {
        SimpleDateFormat(getBestDateTimePattern(Locale.getDefault(), "dMMM"), Locale.getDefault())
    }
    private val time by lazy(LazyThreadSafetyMode.NONE) { DateFormat.getTimeInstance(DateFormat.SHORT) }
    private val date = Date()
    private var yearStart = 0L
    private var yearEnd = 0L

    fun day(seconds: Long): String {
        val now = System.currentTimeMillis()
        if (now !in yearStart until yearEnd) {
            val year = Calendar.getInstance()
            val current = year.get(Calendar.YEAR)
            year.clear()
            year.set(current, Calendar.JANUARY, 1)
            yearStart = year.timeInMillis
            year.set(current + 1, Calendar.JANUARY, 1)
            yearEnd = year.timeInMillis
        }
        date.time = seconds * 1000
        return (if (date.time in yearStart until yearEnd) short else long).format(date)
    }

    fun dayAndTime(seconds: Long): String = day(seconds) + ", " + time.format(Date(seconds * 1000))
}
