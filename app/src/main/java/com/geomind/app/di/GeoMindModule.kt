package com.geomind.app.di

import android.app.Application
import com.geomind.app.GeoMindApplication
import com.geomind.app.engine.LocalTaskParser
import com.geomind.app.engine.RouteDetourEngine
import com.geomind.app.engine.ScreenshotOcrEngine
import com.geomind.app.service.AmapWalkingRouteService
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
internal object GeoMindModule {
    @Provides fun application(app: Application): GeoMindApplication = app as GeoMindApplication
    @Provides fun database(app: GeoMindApplication) = app.database
    @Provides fun mapAccess(app: GeoMindApplication) = app.amapAccess
    @Provides fun walking(app: GeoMindApplication) = AmapWalkingRouteService(app.amapAccess)
    @Provides fun routeEngine() = RouteDetourEngine()
    @Provides fun screenshotOcr() = ScreenshotOcrEngine()
    @Provides @Singleton fun localParser() = LocalTaskParser()
}
