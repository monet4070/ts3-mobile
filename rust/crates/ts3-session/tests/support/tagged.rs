use ts3_wire::ParsedCommand;

pub(super) fn replies(command: &ParsedCommand, stale_only: bool) -> Vec<String> {
    let code = command.first_row().unwrap().get_u32("return_code").unwrap();
    let mut responses = Vec::new();
    let mut result = 0;
    match command.name.as_str() {
        "sendtextmessage" if stale_only => {
            return vec![format!("error id=0 return_code={}", code - 1)];
        }
        "clientpoke" => {
            // Stale, untagged and malformed replies cannot complete the poke.
            responses.push(format!("error id=0 return_code={}", code - 1));
            responses.push("error id=0".into());
            responses.push(format!("error id=invalid return_code={code}"));
            responses.push(format!("error id=-1 return_code={code}"));
            result = 2568;
        }
        "clientinfo" => {
            responses.push(format!(
                "clid=11 client_nickname=Stale return_code={}",
                code - 1
            ));
            responses.push("clid=11 client_nickname=Peer".into());
        }
        _ => {}
    }
    responses.push(format!("error id={result} return_code={code}"));
    responses
}
