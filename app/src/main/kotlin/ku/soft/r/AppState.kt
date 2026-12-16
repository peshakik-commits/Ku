package ku.soft.r

/** Whether a Ku screen is in front of the person right now. */
object AppState {
    @Volatile var visible: Boolean = false
}
