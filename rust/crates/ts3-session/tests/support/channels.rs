use super::{Case, ParsedCommand};

pub(super) fn replies(case: Case, command: &ParsedCommand) -> Option<Vec<(u64, String)>> {
    if command.name == "whoami" {
        if let Case::IdentityReply(row, result) = case {
            let code = command.first_row()?.get("return_code")?;
            return Some(vec![
                (0, row.into()),
                (
                    0,
                    format!("error id={result} msg=fixture return_code={code}"),
                ),
            ]);
        }
    }
    if case == Case::RepeatEntry && command.name == "clientpoke" {
        return Some(vec![
            (
                0,
                "notifycliententerview clid=10 ctid=1 client_input_muted=1".into(),
            ),
            (0, "error id=0 msg=ok".into()),
        ]);
    }
    if command.name != "clientmove" {
        return None;
    }
    let row = command.first_row()?;
    let code = row.get("return_code")?;
    let ok = format!("error id=0 msg=ok return_code={code}");
    let moved =
        "notifyclientmoved ctid=2 clid=11|clid=10 client_channel_group_id=9 client_talk_power=25";
    match case {
        Case::MoveBeforeReply => Some(vec![(0, moved.into()), (0, "error id=0 msg=ok".into())]),
        Case::MoveAfterReply => Some(vec![(0, ok), (40, moved.into())]),
        Case::MovePeerOnly => Some(vec![
            (0, ok),
            (0, "notifyclientmoved clid=11 ctid=2".into()),
        ]),
        Case::MoveDenied(id) => Some(vec![(
            0,
            format!("error id={id} msg=denied return_code={code}"),
        )]),
        _ => None,
    }
}
