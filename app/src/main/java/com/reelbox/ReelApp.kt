package com.reelbox

import android.app.Application
import com.reelbox.data.AppDb
import com.reelbox.data.SiteRepository

class ReelApp : Application() {
    val db by lazy { AppDb.create(this) }
    val repo by lazy { SiteRepository(db.siteAddressDao()) }
}
