package com.music.aria.ui

import com.music.aria.data.catalog.metadata.*
import com.music.aria.data.providers.*

// Native rank is a relevance signal only. Never manufacture a provider ID.
internal fun dominantArtistSpelling(input:String, ranked:List<List<String>>):String? {
    val query=ariaSearchFold(input)
    if(query.length !in 5..64 || query.count { it.isLetter() }<5) return null
    val votes=ranked.mapNotNull { it.firstOrNull() }.groupBy { ariaSearchFold(it) }
    val winner=votes.entries.singleOrNull { it.value.size>=2 && it.value.size*2>ranked.size } ?:return null
    if(!oneArtistEdit(query,winner.key))return null
    // Do not collapse two IDs with the same name from a single source.
    if(ranked.any { list->list.count { ariaSearchFold(it)==winner.key }>1 })return null
    return winner.value.first()
}

private fun oneArtistEdit(query:String,name:String):Boolean {
    if(name==query || kotlin.math.abs(name.length-query.length)>1)return false
    val i=name.commonPrefixWith(query).length
    return when {
        name.length>query.length -> name.drop(i+1)==query.drop(i)
        name.length<query.length -> query.drop(i+1)==name.drop(i)
        else -> name.drop(i+1)==query.drop(i+1) ||
            (i+1<name.length && name[i]==query[i+1] && name[i+1]==query[i] && name.drop(i+2)==query.drop(i+2))
    }
}

// Each list represents the names of one independent, verified identity.
// An exact work title does not establish an exact artist match.
internal fun verifiedArtistSpelling(input:String, verified:List<List<String>>):String? {
    val query=ariaSearchFold(input)
    if(query.length !in 5..64 || query.count{it.isLetter()}<5)return null
    if(verified.any{names->names.any{ariaSearchFold(it)==query}})return null
    return verified.mapNotNull{names->
        names.firstOrNull{oneArtistEdit(query,ariaSearchFold(it))}
    }.singleOrNull()
}
