//! Mesin audio Windows untuk Pita.
//!
//! Memakai `Windows.Media.Playback.MediaPlayer` (Media Foundation) dan menghubungkannya ke
//! System Media Transport Controls, sehingga tombol media keyboard/headset, flyout volume, dan
//! layar kunci Windows bekerja. Kotlin memanggil fungsi C di bawah lewat JNA dan menarik kejadian
//! dengan `pita_poll_event` supaya tidak ada callback lintas thread ke JVM.

use std::collections::VecDeque;
use std::panic::catch_unwind;
use std::sync::{Mutex, OnceLock};
use windows::core::{Result, HSTRING};
use windows::Foundation::{TimeSpan, TypedEventHandler, Uri};
use windows::Media::Core::MediaSource;
use windows::Media::Playback::{MediaPlaybackState, MediaPlayer, MediaPlayerAudioCategory};
use windows::Media::{
    MediaPlaybackStatus, MediaPlaybackType, SystemMediaTransportControlsButton as Button,
    SystemMediaTransportControlsTimelineProperties,
};
use windows::Storage::Streams::RandomAccessStreamReference;
use windows::Win32::System::Com::CoIncrementMTAUsage;
use windows::Win32::UI::WindowsAndMessaging::{
    SystemParametersInfoW, SPI_GETCLIENTAREAANIMATION, SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS,
};

const EV_ENDED: i64 = 1;
const EV_FAILED: i64 = 2;
const EV_OPENED: i64 = 3;
const EV_PLAY: i64 = 10;
const EV_PAUSE: i64 = 11;
const EV_NEXT: i64 = 12;
const EV_PREV: i64 = 13;
const EV_STOP: i64 = 14;
const EV_SEEK: i64 = 15;

static PLAYER: OnceLock<MediaPlayer> = OnceLock::new();
static EVENTS: Mutex<VecDeque<i64>> = Mutex::new(VecDeque::new());

/// Kejadian dikemas sebagai `jenis << 40 | data`.
fn push(kind: i64, data: i64) {
    if let Ok(mut q) = EVENTS.lock() {
        q.push_back((kind << 40) | (data & 0xFF_FFFF_FFFF));
        if q.len() > 256 {
            q.pop_front();
        }
    }
}

fn ms(t: TimeSpan) -> i64 {
    t.Duration / 10_000
}

fn span(ms: i64) -> TimeSpan {
    TimeSpan { Duration: ms.max(0) * 10_000 }
}

unsafe fn text(p: *const u16) -> HSTRING {
    if p.is_null() {
        return HSTRING::new();
    }
    let mut n = 0;
    while *p.add(n) != 0 {
        n += 1;
    }
    HSTRING::from_wide(std::slice::from_raw_parts(p, n))
}

fn build() -> Result<MediaPlayer> {
    unsafe { CoIncrementMTAUsage()? };
    let player = MediaPlayer::new()?;
    player.SetAudioCategory(MediaPlayerAudioCategory::Media)?;
    player.SetAutoPlay(false)?;
    // Antrean dikelola Kotlin, jadi integrasi otomatis dimatikan dan SMTC diisi manual.
    player.CommandManager()?.SetIsEnabled(false)?;

    player.MediaEnded(&TypedEventHandler::new(|_, _| {
        push(EV_ENDED, 0);
        Ok(())
    }))?;
    player.MediaOpened(&TypedEventHandler::new(|_, _| {
        push(EV_OPENED, 0);
        Ok(())
    }))?;
    player.MediaFailed(&TypedEventHandler::new(
        |_, args: windows::core::Ref<'_, windows::Media::Playback::MediaPlayerFailedEventArgs>| {
            let code = args.as_ref().and_then(|a| a.Error().ok()).map(|e| e.0 as i64).unwrap_or(0);
            push(EV_FAILED, code);
            Ok(())
        },
    ))?;

    let smtc = player.SystemMediaTransportControls()?;
    smtc.SetIsEnabled(true)?;
    smtc.SetIsPlayEnabled(true)?;
    smtc.SetIsPauseEnabled(true)?;
    smtc.SetIsStopEnabled(true)?;
    smtc.ButtonPressed(&TypedEventHandler::new(
        |_, args: windows::core::Ref<'_, windows::Media::SystemMediaTransportControlsButtonPressedEventArgs>| {
            if let Some(a) = args.as_ref() {
                match a.Button()? {
                    Button::Play => push(EV_PLAY, 0),
                    Button::Pause => push(EV_PAUSE, 0),
                    Button::Next => push(EV_NEXT, 0),
                    Button::Previous => push(EV_PREV, 0),
                    Button::Stop => push(EV_STOP, 0),
                    _ => {}
                }
            }
            Ok(())
        },
    ))?;
    smtc.PlaybackPositionChangeRequested(&TypedEventHandler::new(
        |_, args: windows::core::Ref<'_, windows::Media::PlaybackPositionChangeRequestedEventArgs>| {
            if let Some(a) = args.as_ref() {
                push(EV_SEEK, ms(a.RequestedPlaybackPosition()?));
            }
            Ok(())
        },
    ))?;
    Ok(player)
}

/// Menjalankan aksi pada pemutar; mengembalikan 0 bila sukses, HRESULT bila gagal, -1 bila belum siap.
fn with(f: impl FnOnce(&MediaPlayer) -> Result<()> + std::panic::UnwindSafe) -> i32 {
    catch_unwind(|| match PLAYER.get() {
        Some(p) => f(p).map(|_| 0).unwrap_or_else(|e| e.code().0),
        None => -1,
    })
    .unwrap_or(-2)
}

#[no_mangle]
pub extern "C" fn pita_init() -> i32 {
    catch_unwind(|| {
        if PLAYER.get().is_some() {
            return 0;
        }
        match build() {
            Ok(p) => {
                let _ = PLAYER.set(p);
                0
            }
            Err(e) => e.code().0,
        }
    })
    .unwrap_or(-2)
}

/// # Safety
/// Semua pointer harus null atau string UTF-16 yang diakhiri nol.
#[no_mangle]
pub unsafe extern "C" fn pita_load(
    url: *const u16,
    title: *const u16,
    artist: *const u16,
    art: *const u16,
    start_ms: i64,
    play: i32,
) -> i32 {
    let (url, title, artist, art) = (text(url), text(title), text(artist), text(art));
    with(move |p| {
        let source = MediaSource::CreateFromUri(&Uri::CreateUri(&url)?)?;
        p.SetSource(&source)?;
        if start_ms > 0 {
            p.PlaybackSession()?.SetPosition(span(start_ms))?;
        }
        let up = p.SystemMediaTransportControls()?.DisplayUpdater()?;
        up.ClearAll()?;
        up.SetType(MediaPlaybackType::Music)?;
        up.MusicProperties()?.SetTitle(&title)?;
        up.MusicProperties()?.SetArtist(&artist)?;
        if !art.is_empty() {
            if let Ok(r) = Uri::CreateUri(&art).and_then(|u| RandomAccessStreamReference::CreateFromUri(&u)) {
                let _ = up.SetThumbnail(&r);
            }
        }
        up.Update()?;
        if play != 0 {
            p.Play()?;
        }
        Ok(())
    })
}

#[no_mangle]
pub extern "C" fn pita_play() -> i32 {
    with(|p| p.Play())
}

#[no_mangle]
pub extern "C" fn pita_pause() -> i32 {
    with(|p| p.Pause())
}

#[no_mangle]
pub extern "C" fn pita_stop() -> i32 {
    with(|p| {
        p.Pause()?;
        p.SetSource(None)?;
        let s = p.SystemMediaTransportControls()?;
        s.DisplayUpdater()?.ClearAll()?;
        s.SetPlaybackStatus(MediaPlaybackStatus::Closed)
    })
}

#[no_mangle]
pub extern "C" fn pita_seek(position_ms: i64) -> i32 {
    with(move |p| p.PlaybackSession()?.SetPosition(span(position_ms)))
}

#[no_mangle]
pub extern "C" fn pita_set_volume(v: f64) -> i32 {
    with(move |p| p.SetVolume(v.clamp(0.0, 1.0)))
}

#[no_mangle]
pub extern "C" fn pita_position() -> i64 {
    PLAYER.get().and_then(|p| p.PlaybackSession().ok()?.Position().ok()).map(ms).unwrap_or(0)
}

#[no_mangle]
pub extern "C" fn pita_duration() -> i64 {
    PLAYER.get().and_then(|p| p.PlaybackSession().ok()?.NaturalDuration().ok()).map(ms).unwrap_or(0)
}

/// 0 kosong, 1 membuka, 2 buffering, 3 memutar, 4 jeda.
#[no_mangle]
pub extern "C" fn pita_state() -> i32 {
    PLAYER
        .get()
        .and_then(|p| p.PlaybackSession().ok()?.PlaybackState().ok())
        .map(|s: MediaPlaybackState| s.0)
        .unwrap_or(0)
}

/// Menyelaraskan status, garis waktu, dan tombol next/previous di kontrol media Windows.
#[no_mangle]
pub extern "C" fn pita_sync_smtc(can_next: i32, can_prev: i32) -> i32 {
    with(move |p| {
        let s = p.SystemMediaTransportControls()?;
        s.SetIsNextEnabled(can_next != 0)?;
        s.SetIsPreviousEnabled(can_prev != 0)?;
        let session = p.PlaybackSession()?;
        s.SetPlaybackStatus(match session.PlaybackState()? {
            MediaPlaybackState::Playing => MediaPlaybackStatus::Playing,
            MediaPlaybackState::Paused => MediaPlaybackStatus::Paused,
            MediaPlaybackState::None => MediaPlaybackStatus::Closed,
            _ => MediaPlaybackStatus::Changing,
        })?;
        let t = SystemMediaTransportControlsTimelineProperties::new()?;
        let end = session.NaturalDuration()?;
        t.SetStartTime(span(0))?;
        t.SetMinSeekTime(span(0))?;
        t.SetEndTime(end)?;
        t.SetMaxSeekTime(end)?;
        t.SetPosition(session.Position()?)?;
        s.UpdateTimelineProperties(&t)
    })
}

#[no_mangle]
pub extern "C" fn pita_poll_event() -> i64 {
    EVENTS.lock().ok().and_then(|mut q| q.pop_front()).unwrap_or(0)
}

/// 1 bila pengguna mematikan efek animasi di Pengaturan Windows.
#[no_mangle]
pub extern "C" fn pita_reduced_motion() -> i32 {
    let mut on: i32 = 1;
    let ok = unsafe {
        SystemParametersInfoW(
            SPI_GETCLIENTAREAANIMATION,
            0,
            Some(&mut on as *mut i32 as *mut _),
            SYSTEM_PARAMETERS_INFO_UPDATE_FLAGS(0),
        )
    };
    (ok.is_ok() && on == 0) as i32
}
