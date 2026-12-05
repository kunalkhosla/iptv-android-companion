package com.khouch.tv.di

import com.khouch.tv.data.api.ApiFactory
import com.khouch.tv.data.auth.CredentialStore
import com.khouch.tv.data.auth.PersistentCookieJar
import com.khouch.tv.data.prefs.UserPrefs
import com.khouch.tv.data.repo.KhouchRepository
import com.khouch.tv.ui.detail.MovieDetailViewModel
import com.khouch.tv.ui.detail.SeriesDetailViewModel
import com.khouch.tv.ui.guide.TvGuideViewModel
import com.khouch.tv.ui.home.HindiCollectionViewModel
import com.khouch.tv.ui.home.HomeRailsViewModel
import com.khouch.tv.ui.login.LoginViewModel
import com.khouch.tv.ui.login.ServerUrlViewModel
import com.khouch.tv.ui.player.PlayerViewModel
import com.khouch.tv.ui.profile.ProfilePickerViewModel
import com.khouch.tv.ui.search.SearchViewModel
import com.khouch.tv.ui.settings.SettingsViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.androidx.viewmodel.dsl.viewModel
import org.koin.dsl.module

val appModule = module {
    single { PersistentCookieJar(androidContext()) }
    single { CredentialStore(androidContext()) }
    single { ApiFactory(get(), androidContext(), get()) }
    single { UserPrefs(androidContext()) }
    single { KhouchRepository(get(), get(), get(), get()) }
    single { com.khouch.tv.remote.TvRemote(get(), get(), androidContext()) }

    viewModel { ServerUrlViewModel(get()) }
    viewModel { LoginViewModel(get()) }
    viewModel { ProfilePickerViewModel(get()) }
    viewModel { TvGuideViewModel(get()) }
    viewModel { HomeRailsViewModel(get()) }
    viewModel { com.khouch.tv.ui.home.MixedHomeViewModel(get()) }
    viewModel { HindiCollectionViewModel(get()) }
    viewModel { SearchViewModel(get()) }
    viewModel { SettingsViewModel(get(), get(), get(), androidContext()) }
    viewModel { (id: Int) -> MovieDetailViewModel(get(), id) }
    viewModel { (id: Int) -> SeriesDetailViewModel(get(), id) }
    viewModel { (id: Long) -> com.khouch.tv.ui.detail.DiskSeriesDetailViewModel(get(), id) }
    viewModel { (name: String) -> com.khouch.tv.ui.detail.PersonCreditsViewModel(get(), name) }
    viewModel { (id: Long) -> com.khouch.tv.ui.detail.CollectionViewModel(get(), id) }
    viewModel { com.khouch.tv.ui.movienight.MovieNightViewModel(get()) }
    // Six args: koin's ParametersHolder destructures only five, so the last is read by index.
    viewModel { p ->
        PlayerViewModel(get(), p.get(0), p.get(1), p.get(2), p.get(3), p.get(4), p.get(5))
    }
}
