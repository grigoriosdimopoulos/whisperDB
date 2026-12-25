package com.whisperlm.app.core

import java.io.IOException

/** Something went wrong, and [message] says it in words that are meant for the person who uses the app. */
open class Complaint(message: String) : IOException(message)

/** What to tell somebody about this. The messages of the system are English and meant for programmers. */
fun Throwable.inWords(otherwise: String): String = (this as? Complaint)?.message ?: otherwise
