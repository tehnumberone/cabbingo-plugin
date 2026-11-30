package com.cabbingo;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** The server's GET /plugin/key answer. Names and sources in lower case. */
class Wants
{
	long start;
	long end;
	// the logged-in player is on the team's list, before, during and after the bingo (Team.fetch sends the name); null: a
	// self-hosted worker from before 1.2.0
	Boolean onTeam;
	boolean offTeam; // the bingo runs and the logged-in player is not on the team's list (Team.fetch sends the name)
	String name; // the bingo's title
	String mode; // the game mode; none (an older server) is Bingo
	Set<String> items = new HashSet<>();
	// the items of open Skilling sides, in groups with how many more finish a side (SkillCounter.Goal). Only skill
	// counts go to them, never a kill (2026-11-03).
	List<SkillCounter.Goal> skill = new ArrayList<>();
	Set<String> uniques = new HashSet<>(); // every boss's uniques: a kill with one never joins a batch
	Map<String, Double> sources;
	double big;
	List<Finished> finished = new ArrayList<>(); // the tile sides the team finished
	List<KillRules.Goal> kc = new ArrayList<>(); // kill count sides still open, with their food rules (2026-11-06)
	List<KillRules.Event> events = new ArrayList<>(); // the team's random events with gear or inventory rules (2026-11-07)
	// a self-hosted bingo's open XP tiles the plugin counts (none while TempleOSRS counts them, 2026-11-15)
	List<Skilling.XpGoal> xp = new ArrayList<>();
	BoardOverlay.Board board; // the in-game board; null for snakes and ladders or an older server (2026-11-12)
	BoardOverlay.Board snakes; // the same of a snakes and ladders bingo: the team's square and rolls (2026-11-29)
	String rev; // the server's fingerprint of all this; every post's answer carries the current one (X-Rev)

	// on the team's list; an older worker says only who is off it, and everyone else is welcomed as before
	boolean listed()
	{
		return onTeam == null ? !offTeam : onTeam;
	}
}

/** A tile side, row, column or diagonal the team finished (Wants.finished). */
class Finished
{
	String id;
	String title;
	int points; // what it gives: a flipped side the tile's double, a row or column its bonus
	String description;
	boolean wait; // only drops that wait for a captain's approval finish it
}
