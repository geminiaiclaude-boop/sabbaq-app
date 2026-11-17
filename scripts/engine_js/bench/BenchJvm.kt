fun main(args: Array<String>) {
    val samples = java.io.File(args[0]).readText(Charsets.UTF_8)
    val policy = java.io.File(args[1]).readText(Charsets.UTF_8)
    print(benchCore(samples, policy, args[2].toInt()))
}
