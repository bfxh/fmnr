//! Windows 自带 OCR：`Windows.Media.Ocr`。零安装、零模型文件。
//! 认不出（缺语言包）就返回错误，让上层显示原因，不静默。

use std::path::Path;
use windows::core::HSTRING;
use windows::Graphics::Imaging::BitmapDecoder;
use windows::Media::Ocr::OcrEngine;
use windows::Storage::FileAccessMode;
use windows::Storage::StorageFile;
use windows::Win32::System::WinRT::{RoInitialize, RO_INIT_MULTITHREADED};

pub fn recognize(path: &Path) -> Result<String, String> {
    unsafe {
        // 已经初始化过（S_FALSE / RPC_E_CHANGED_MODE）也继续：WinRT 只要初始化一次。
        let _ = RoInitialize(RO_INIT_MULTITHREADED);
    }
    let h = HSTRING::from(path.to_string_lossy().as_ref());
    let file = StorageFile::GetFileFromPathAsync(&h)
        .and_then(|op| op.join())
        .map_err(|e| format!("打开图片失败：{e}"))?;
    let stream = file
        .OpenAsync(FileAccessMode::Read)
        .and_then(|op| op.join())
        .map_err(|e| format!("读图片失败：{e}"))?;
    let decoder = BitmapDecoder::CreateAsync(&stream)
        .and_then(|op| op.join())
        .map_err(|e| format!("解码图片失败：{e}"))?;
    let bitmap = decoder
        .GetSoftwareBitmapAsync()
        .and_then(|op| op.join())
        .map_err(|e| format!("取位图失败：{e}"))?;
    let engine = OcrEngine::TryCreateFromUserProfileLanguages()
        .map_err(|e| format!("系统 OCR 不可用（可能没装语言包）：{e}"))?;
    let result = engine
        .RecognizeAsync(&bitmap)
        .and_then(|op| op.join())
        .map_err(|e| format!("识别失败：{e}"))?;
    let text = result.Text().map_err(|e| format!("取识别文本失败：{e}"))?;
    Ok(text.to_string_lossy())
}
