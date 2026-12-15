commands += Command.command("decaf4jClasspath") { state =>
  val extracted = Project.extract(state)
  val module = new java.io.File(sys.props("decaf4j.module")).getCanonicalFile.toPath
  val out = new java.io.PrintWriter(new java.io.File(sys.props("decaf4j.output")), "UTF-8")
  try {
    val bases = extracted.structure.allProjectRefs.map(ref => ref -> extracted.get(ref / baseDirectory).getCanonicalFile.toPath)
    val containing = bases.filter { case (_, base) => module.startsWith(base) }
    if (containing.isEmpty) {
      out.println("!No project of the sbt build has " + module + " in it")
      state
    } else {
      val ref = containing.maxBy { case (_, base) => base.getNameCount }._1
      val config = if (sys.props.get("decaf4j.tests").contains("true")) Test else Runtime
      val (next, classpath) = extracted.runTask(ref / config / fullClasspath, state)
      for (entry <- classpath) {
        out.println(entry.data.getAbsolutePath)
      }
      next
    }
  } finally {
    out.close()
  }
}
