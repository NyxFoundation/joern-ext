use std::process::Command;

#[get("/archive/{name}")]
fn archive(name: String) -> String {
    let out = Command::new("sh")
        .arg("-c")
        .arg(format!("tar czf /tmp/out.tgz {}", name))
        .output()
        .unwrap();
    String::from_utf8_lossy(&out.stdout).to_string()
}

fn main() {}
