package cn.a10miaomiao.bilimiao.compose.pages.player

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import cn.a10miaomiao.bilimiao.compose.base.BottomSheetState
import cn.a10miaomiao.bilimiao.compose.base.ComposePage
import cn.a10miaomiao.bilimiao.compose.common.diViewModel
import cn.a10miaomiao.bilimiao.compose.common.localContentInsets
import cn.a10miaomiao.bilimiao.compose.common.mypage.PageConfig
import cn.a10miaomiao.bilimiao.compose.common.navigation.PageNavigation
import cn.a10miaomiao.bilimiao.compose.common.toPaddingValues
import com.a10miaomiao.bilimiao.comm.delegate.player.BasePlayerDelegate
import com.a10miaomiao.bilimiao.comm.delegate.player.PlayerDelegateImpl
import com.a10miaomiao.bilimiao.comm.delegate.player.entity.PlayerChapter
import kotlinx.serialization.Serializable
import org.kodein.di.DI
import org.kodein.di.DIAware
import org.kodein.di.instance

/**
 * 播放器章节列表（从播放器左下角“章节 · xx”入口打开）。
 */
@Serializable
class VideoChaptersPage : ComposePage {

    @Composable
    override fun Content() {
        val viewModel: VideoChaptersViewModel = diViewModel {
            VideoChaptersViewModel(it)
        }
        VideoChaptersPageContent(viewModel)
    }
}

private class VideoChaptersViewModel(
    override val di: DI,
) : ViewModel(), DIAware {

    private val playerDelegate by instance<BasePlayerDelegate>()
    private val bottomSheetState by instance<BottomSheetState>()
    private val pageNavigation by instance<PageNavigation>()

    val sourceState get() = playerDelegate.sourceState
    val currentPosition get() = playerDelegate.currentPosition

    fun jumpTo(chapter: PlayerChapter) {
        playerDelegate.seekTo(chapter.startMillis)
        // 从播放器左下角入口打开时是 BottomSheet；其他入口按普通页面返回
        if (bottomSheetState.page.value != null) {
            bottomSheetState.close()
        } else {
            pageNavigation.popBackStack()
        }
    }
}

@Composable
private fun VideoChaptersPageContent(
    viewModel: VideoChaptersViewModel
) {
    PageConfig(title = "章节")
    val windowInsets = localContentInsets()

    val sourceState by viewModel.sourceState.collectAsState()
    val currentPosition by viewModel.currentPosition.collectAsState()
    val chapters = sourceState.chapters
    val currentIndex = chapters.indexOfLast { currentPosition >= it.startMillis }
    val listState = rememberLazyListState()

    // 打开时把当前播放的章节滚到可见位置
    LaunchedEffect(chapters) {
        if (chapters.isNotEmpty()) {
            listState.scrollToItem(currentIndex.coerceIn(0, chapters.lastIndex))
        }
    }

    if (chapters.isEmpty()) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(windowInsets.toPaddingValues())
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = "当前视频没有章节分段",
                color = MaterialTheme.colorScheme.outline,
            )
        }
        return
    }

    LazyColumn(
        state = listState,
        modifier = Modifier
            .fillMaxSize()
            .padding(windowInsets.toPaddingValues()),
        contentPadding = PaddingValues(bottom = 16.dp)
    ) {
        itemsIndexed(
            items = chapters,
            key = { index, chapter -> "${chapter.fromSeconds}-${chapter.toSeconds}-$index" },
        ) { index, chapter ->
            val active = index == currentIndex
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(10.dp))
                    .background(
                        if (active) {
                            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                        } else {
                            Color.Transparent
                        }
                    )
                    .clickable { viewModel.jumpTo(chapter) }
                    .padding(horizontal = 12.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (active) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "当前章节",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp),
                    )
                } else {
                    Spacer(Modifier.size(18.dp))
                }
                Spacer(Modifier.width(8.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = chapter.title,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (active) FontWeight.SemiBold else FontWeight.Normal,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = "${PlayerDelegateImpl.formatTime(chapter.startMillis)} - " +
                            PlayerDelegateImpl.formatTime(chapter.endMillis),
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }
            Spacer(Modifier.height(4.dp))
        }
    }
}
