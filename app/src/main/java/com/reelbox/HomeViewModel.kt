package com.reelbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.reelbox.source.ChallengeException
import com.reelbox.source.Sources
import com.reelbox.source.VideoItem
import com.reelbox.source.VideoSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

data class HomeState(
    val sourceId: String = Sources.all.first().id,
    val query: String = "",
    val items: List<VideoItem> = emptyList(),
    val loading: Boolean = false,
    val hasMore: Boolean = true,
    val error: String? = null,
    val challenge: String? = null,
)

class HomeViewModel(private val app: ReelApp) : ViewModel() {
    private val _state = MutableStateFlow(HomeState())
    val state: StateFlow<HomeState> = _state.asStateFlow()
    private var page = 0
    private var job: Job? = null

    init { loadNext() }

    fun setSource(id: String) { if (id != _state.value.sourceId) reset(id, "") }
    fun search(q: String) = reset(_state.value.sourceId, q)

    private fun reset(sourceId: String, query: String) {
        job?.cancel()
        page = 0
        _state.value = HomeState(sourceId = sourceId, query = query)
        loadNext()
    }

    /** 人机验证完成后调用：清除标记，列表为空则重新加载。 */
    fun consumeChallenge() {
        _state.update { it.copy(challenge = null) }
        if (_state.value.items.isEmpty()) loadNext()
    }

    fun loadNext() {
        val s = _state.value
        if (s.loading || !s.hasMore) return
        _state.update { it.copy(loading = true, error = null) }
        job = viewModelScope.launch {
            val src = Sources.byId(s.sourceId)
            val next = page + 1
            var r = attempt(src, s.query, next)
            val e = r.exceptionOrNull()
            // 非验证类失败：自动切换备用地址再试一次
            if (e != null && e !is ChallengeException && app.repo.failover(src.id)) r = attempt(src, s.query, next)
            r.onSuccess { list ->
                _state.update { cur ->
                    val known = cur.items.map { it.pageUrl }.toSet()
                    val fresh = list.filter { it.pageUrl !in known }
                    page = next
                    cur.copy(items = cur.items + fresh, hasMore = fresh.isNotEmpty())
                }
            }.onFailure { ex ->
                _state.update {
                    if (ex is ChallengeException) it.copy(error = "需要人机验证", challenge = ex.url)
                    else it.copy(error = if (ex is IllegalStateException && ex.message?.startsWith("尚未") == true) ex.message
                        else "无法连接或解析失败：${ex.message}。请检查或更换地址")
                }
            }
            _state.update { it.copy(loading = false) }
        }
    }

    private suspend fun attempt(src: VideoSource, q: String, p: Int): Result<List<VideoItem>> {
        val base = app.repo.activeUrl(src.id)
            ?: return Result.failure(IllegalStateException("尚未设置“${src.name}”的地址，请到“地址”页添加"))
        return try {
            Result.success(if (q.isBlank()) src.list(base, p) else src.search(base, q, p))
        } catch (e: CancellationException) { throw e } catch (e: Exception) { Result.failure(e) }
    }
}
