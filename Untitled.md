

I'd like to create a small clojure project with ui.  Name = "monocle" (namespace mlimotte.monocle*). The project will be a viewer for Beads.   At this point we're just scaffolding a mostly empty project.  After that I'll create a speckit constituition and describe the initial functionality.

- No database
- init a new git repo here, with no remote
- I use jj as a git wrapper as always
- dev/user.clj with a `(go)`
- We'll want to set up a simple integrant "system" 
  
Look at ../thread for my standard practices:
- UI guidelines.. There is a UI, so we'll want Datastar deps (for deps.edn). And also all the memories/markdown about UI and javascript and css guidelines.
- Initi bd without "git" instructions in monocle (set up similar to how thread's bd is set up)
- Instructions for jj (look in CLAUDE.md and AGENTS.md)
- how "system" (integrant) is set up.

----

/speckit-constitution Knowing what I've already told you about the project and looking at the constitution in thread, create one here.  Remember, no datomic database, so don't need any rules related to db.  But we do need the UI / javascript rules.

---
specify
The project will be a viewer/editor for `bd`.  So a view of `db list` with drill down , sorting, filtering, and CRUD type activities.  All of which will be implemented by shelling to use `bd`.  

We'll need a bash wrapper to launch it-- `bin/monocle`.  This starts a server and opens chrome to that page. 

I have multiple bd databases (e.g. this dir, ../thread, ../other/otherdb, etc). So first thing is a top nav, with a drop down to switch between them or add a new one).  A local (in this dir) config file (JSON) can contain the list of projects/bd-databases (what is the right terminology for a "bd database"?).

This first step should be a read only view of `bd list`.  ../thread has some Datastar "grid" component that I think you can re-use.


