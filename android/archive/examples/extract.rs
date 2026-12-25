//! Unpacks an archive on the PC, for testing, as the app's import button does: extract ARCHIVE FOLDER

use std::{fs::File, path::Path, sync::atomic::Ordering, time::Instant};

fn main() {
    let args: Vec<String> = std::env::args().collect();
    if args.len() != 3 {
        eprintln!("usage: extract ARCHIVE FOLDER");
        std::process::exit(2);
    }
    let file = File::open(&args[1]).expect("can't open the archive");
    if std::env::var_os("SHOW_7Z_METHODS").is_some() {
        println!("{:?}", iwannaopen_archive::sevenz::methods(&file).map_err(|e| e.to_string()));
    }
    let progress = iwannaopen_archive::Progress::default();
    let start = Instant::now();
    let target = Path::new(&args[2]);
    match iwannaopen_archive::extract(&file, target, &progress) {
        Ok(files) => println!("{} files, {} bytes in {:.2?}", files, progress.done.load(Ordering::Relaxed), start.elapsed()),
        Err(e) => {
            eprintln!("error: {}", e);
            std::process::exit(1);
        },
    }
    // Then, as the app does, any IExpress self-extractors that were in it
    let start = Instant::now();
    match iwannaopen_archive::unpack_self_extractors(target, &progress) {
        Ok(0) => {},
        Ok(n) => println!("{} self-extracting exes unpacked in {:.2?}", n, start.elapsed()),
        Err(e) => {
            eprintln!("error unpacking a self-extractor: {}", e);
            std::process::exit(1);
        },
    }
}
