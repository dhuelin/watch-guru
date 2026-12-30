package dev.huelin.watchguru.ui.components

/** What the foot of a list that arrives a page at a time shows (#408, #515). */
enum class ListEnd {
    /** There may be more: the last rows coming into view ask for it. */
    MORE,

    /** The next page is on its way. */
    LOADING,

    /** The next page failed. A button asks again; scrolling does not. */
    FAILED,

    /** Everything is here. */
    COMPLETE,
    ;

    /**
     * What a reload that failed leaves, with the rows still on screen. The
     * page it dropped on its way is asked for by the button: nothing new
     * comes into view to ask.
     */
    fun afterFailedReload(): ListEnd = if (this == LOADING) FAILED else this

    companion object {
        /** After a page of [size] rows, where a full one has [full]. */
        fun after(size: Int, full: Int): ListEnd = if (size < full) COMPLETE else MORE
    }
}
