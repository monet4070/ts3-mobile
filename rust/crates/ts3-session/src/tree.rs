use std::collections::{BTreeMap, HashSet};

use crate::models::{ChannelRow, Ts3Channel};

/// Exact iterative port of `ChannelTree.flatten`: orders siblings via the TeamSpeak
/// `order_after_id` linked-list chain and keeps malformed/cyclic channels visible rather
/// than dropping them. Uses an explicit stack + visited set, so deep chains cannot overflow
/// the process stack and `pid == cid` / multi-node cycles terminate deterministically.
pub fn flatten_channels(channels: &[Ts3Channel]) -> Vec<ChannelRow> {
    if channels.is_empty() {
        return Vec::new();
    }

    let mut by_parent: BTreeMap<i32, Vec<&Ts3Channel>> = BTreeMap::new();
    for ch in channels {
        by_parent.entry(ch.parent_id).or_default().push(ch);
    }

    let mut result = Vec::with_capacity(channels.len());
    let mut visited = HashSet::with_capacity(channels.len());
    let mut stack: Vec<(&Ts3Channel, u32)> = Vec::new();

    push_children(0, 0, &by_parent, &mut stack);
    drain_stack(&by_parent, &mut visited, &mut stack, &mut result);

    let mut remaining: Vec<&Ts3Channel> = channels.iter().collect();
    remaining.sort_by_key(|c| c.id);
    for ch in remaining {
        if visited.insert(ch.id) {
            result.push(ChannelRow {
                channel: ch.clone(),
                depth: 0,
            });
            push_children(ch.id, 1, &by_parent, &mut stack);
            drain_stack(&by_parent, &mut visited, &mut stack, &mut result);
        }
    }

    result
}

fn push_children<'a>(
    parent_id: i32,
    depth: u32,
    by_parent: &BTreeMap<i32, Vec<&'a Ts3Channel>>,
    stack: &mut Vec<(&'a Ts3Channel, u32)>,
) {
    if let Some(siblings) = by_parent.get(&parent_id) {
        for ch in ordered_siblings(siblings).into_iter().rev() {
            stack.push((ch, depth));
        }
    }
}

fn drain_stack<'a>(
    by_parent: &BTreeMap<i32, Vec<&'a Ts3Channel>>,
    visited: &mut HashSet<i32>,
    stack: &mut Vec<(&'a Ts3Channel, u32)>,
    result: &mut Vec<ChannelRow>,
) {
    while let Some((ch, depth)) = stack.pop() {
        if !visited.insert(ch.id) {
            continue;
        }
        result.push(ChannelRow {
            channel: ch.clone(),
            depth,
        });
        push_children(ch.id, depth.saturating_add(1), by_parent, stack);
    }
}

fn ordered_siblings<'a>(channels: &[&'a Ts3Channel]) -> Vec<&'a Ts3Channel> {
    if channels.len() < 2 {
        return channels.to_vec();
    }
    let mut by_previous: BTreeMap<i32, Vec<&'a Ts3Channel>> = BTreeMap::new();
    for &ch in channels {
        by_previous.entry(ch.order_after_id).or_default().push(ch);
    }

    let mut ordered = Vec::with_capacity(channels.len());
    let mut visited = HashSet::with_capacity(channels.len());
    let mut previous_id = 0i32;

    loop {
        let next = by_previous.get(&previous_id).and_then(|list| {
            list.iter()
                .copied()
                .filter(|c| !visited.contains(&c.id))
                .min_by_key(|c| c.id)
        });
        let Some(ch) = next else {
            break;
        };
        visited.insert(ch.id);
        ordered.push(ch);
        previous_id = ch.id;
    }

    let mut leftovers: Vec<&'a Ts3Channel> = channels
        .iter()
        .copied()
        .filter(|c| !visited.contains(&c.id))
        .collect();
    leftovers.sort_by_key(|c| c.id);
    ordered.extend(leftovers);
    ordered
}
