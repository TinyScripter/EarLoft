package de.kleinabersmart.earloft.testing

import android.content.Context
import android.net.Uri
import com.google.android.gms.common.api.ApiException
import com.google.android.gms.common.api.GoogleApi
import com.google.android.gms.common.api.Status
import com.google.android.gms.tasks.Task
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Asset
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataItemAsset
import com.google.android.gms.wearable.DataItemBuffer
import com.google.android.gms.wearable.PutDataRequest
import java.util.Collections

/**
 * The Data Layer without a watch: records the paths written ([written]); writes to a path given to [failNextWrite] throw like a
 * broken Data Layer (not an [ApiException], which the app handles itself). Everything else answers like an unreachable API.
 */
class FakeDataClient(context: Context) : DataClient(context, GoogleApi.Settings.DEFAULT_SETTINGS) {
    val written: MutableList<String> = Collections.synchronizedList(mutableListOf())

    private val failing: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    /** The next write to [path] throws. */
    fun failNextWrite(path: String) {
        failing += path
    }

    override fun putDataItem(request: PutDataRequest): Task<DataItem> {
        val path = request.uri.path.orEmpty()
        if (failing.remove(path)) throw IllegalStateException("Data Layer broken")
        written += path
        return Tasks.forResult(null)
    }

    private fun <T> unavailable(): Task<T> = Tasks.forException(ApiException(Status.RESULT_INTERNAL_ERROR))

    override fun getDataItem(uri: Uri): Task<DataItem> = unavailable()
    override fun getDataItems(): Task<DataItemBuffer> = unavailable()
    override fun getDataItems(uri: Uri): Task<DataItemBuffer> = unavailable()
    override fun getDataItems(uri: Uri, filterType: Int): Task<DataItemBuffer> = unavailable()
    override fun deleteDataItems(uri: Uri): Task<Int> = unavailable()
    override fun deleteDataItems(uri: Uri, filterType: Int): Task<Int> = unavailable()
    override fun getFdForAsset(asset: Asset): Task<GetFdForAssetResponse> = unavailable()
    override fun getFdForAsset(asset: DataItemAsset): Task<GetFdForAssetResponse> = unavailable()
    override fun addListener(listener: OnDataChangedListener): Task<Void> = unavailable()
    override fun addListener(listener: OnDataChangedListener, uri: Uri, filterType: Int): Task<Void> = unavailable()
    override fun removeListener(listener: OnDataChangedListener): Task<Boolean> = unavailable()
}
