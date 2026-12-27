package mcc.app.data

import android.content.Context
import mcc.core.board.BoardFilter
import mcc.core.board.BoardGrouping
import mcc.core.board.BoardLook

/** the grouping and the filters of the board “Agenda” are kept between launches. The same kind of
 *  storage as [Settings]: private SharedPreferences, excluded from backup; nothing here is a secret. */
class BoardViewStore(ctx: Context) {
    private val p = ctx.getSharedPreferences("our-agenda-view", Context.MODE_PRIVATE)

    fun load(): BoardLook = BoardLook(
        BoardGrouping.parse(p.getString("grouping", null)),
        BoardFilter(search = p.getString("search", null).orEmpty(), product = p.getString("product", null),
            chat = p.getString("chat", null), mine = p.getBoolean("mine", false)))

    fun save(look: BoardLook) {
        p.edit().apply {
            putString("grouping", look.grouping.code)
            putString("search", look.filter.search)
            if (look.filter.product == null) remove("product") else putString("product", look.filter.product)
            if (look.filter.chat == null) remove("chat") else putString("chat", look.filter.chat)
            putBoolean("mine", look.filter.mine)
        }.apply()
    }
}
