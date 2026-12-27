package com.music.aria.ui.screens

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.unit.Velocity

/** A forward user drag at the end, even on a page too short to scroll.
 * Never loads on initial layout, never consumes the gesture. */
internal fun catalogForwardEndDrag(delta:Float,userInput:Boolean,enabled:Boolean,atEnd:Boolean,issued:Boolean):Boolean =
    delta<0f&&userInput&&enabled&&atEnd&&!issued

@Composable
fun Modifier.catalogContinuationGesture(enabled:Boolean,pageKey:Any?,horizontal:Boolean=false,
    atEnd:()->Boolean,onNext:()->Unit):Modifier {
    val currentEnabled=rememberUpdatedState(enabled)
    val currentEnd=rememberUpdatedState(atEnd)
    val currentNext=rememberUpdatedState(onNext)
    val connection=remember(horizontal,pageKey){
        object:NestedScrollConnection {
            private var issued=false
            override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset {
                val delta=if(horizontal)consumed.x+available.x else consumed.y+available.y
                if(catalogForwardEndDrag(delta,source==NestedScrollSource.UserInput,currentEnabled.value,currentEnd.value(),issued)){
                    issued=true
                    currentNext.value()
                }
                return Offset.Zero
            }
            override suspend fun onPostFling(consumed:Velocity,available:Velocity):Velocity {
                issued=false
                return Velocity.Zero
            }
        }
    }
    return nestedScroll(connection)
}
