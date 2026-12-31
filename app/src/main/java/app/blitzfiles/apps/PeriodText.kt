package app.blitzfiles.apps

import app.blitzfiles.R

/** "3 months", "6 months", "1 year". */
val Period.label: Int
    get() = when (this) {
        Period.QUARTER -> R.string.period_3_months
        Period.HALF -> R.string.period_6_months
        Period.YEAR -> R.string.period_1_year
    }
