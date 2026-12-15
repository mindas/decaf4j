commands += Command.command("decaf4jLibraries") { state =>
  val extracted = Project.extract(state)
  val out = new java.io.PrintWriter(new java.io.File(sys.props("decaf4j.output")), "UTF-8")
  var current = state
  def problem(where: String, e: Throwable): Unit = {
    out.println("!" + where + ": " + Option(e.getMessage).getOrElse(e.toString).replace('\n', ' ').replace('\t', ' '))
  }
  try {
    for (ref <- extracted.structure.allProjectRefs) {
      for ((config, label) <- Seq(Compile -> "compile", Runtime -> "runtime", Test -> "test")) {
        try {
          val (resolved, managed) = extracted.runTask(ref / config / managedClasspath, current)
          val (next, unmanaged) = extracted.runTask(ref / config / unmanagedClasspath, resolved)
          current = next
          for (entry <- managed ++ unmanaged) {
            val path = entry.data.getAbsolutePath
            entry.get(moduleID.key) match {
              case Some(id) => out.println(Seq("library", label, id.organization, id.name, id.revision, path).mkString("\t"))
              case None => out.println(Seq("file", label, path).mkString("\t"))
            }
          }
        } catch {
          case e: Exception => problem(ref.project + " " + label, e)
        }
      }
      try {
        val (next, report) = extracted.runTask(ref / updateClassifiers, current)
        current = next
        for {
          configuration <- report.configurations
          module <- configuration.modules
          (artifact, file) <- module.artifacts
          if artifact.classifier.contains("sources")
        } {
          val id = module.module
          out.println(Seq("sources", id.organization, id.name, id.revision, file.getAbsolutePath).mkString("\t"))
        }
      } catch {
        case e: Exception => problem(ref.project + " sources", e)
      }
    }
  } finally {
    out.close()
  }
  current
}
