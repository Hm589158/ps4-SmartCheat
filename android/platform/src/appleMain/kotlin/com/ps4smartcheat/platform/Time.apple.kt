package com.ps4smartcheat.platform

import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSLocale
import platform.Foundation.dateWithTimeIntervalSince1970

actual fun formatLocalTime(millis: Long, style: TimeStyle): String {
    val f = NSDateFormatter()
    when (style) {
        TimeStyle.LOG, TimeStyle.FULL -> {
            f.locale = NSLocale(localeIdentifier = "en_US_POSIX")
            f.dateFormat = if (style == TimeStyle.LOG) "HH:mm:ss" else "yyyy-MM-dd HH:mm:ss"
        }
        TimeStyle.SHORT_TIME, TimeStyle.SHORT_DATE_TIME -> {
            f.dateStyle = if (style == TimeStyle.SHORT_TIME) NSDateFormatterNoStyle else NSDateFormatterShortStyle
            f.timeStyle = NSDateFormatterShortStyle
        }
    }
    return f.stringFromDate(NSDate.dateWithTimeIntervalSince1970(millis / 1000.0))
}
