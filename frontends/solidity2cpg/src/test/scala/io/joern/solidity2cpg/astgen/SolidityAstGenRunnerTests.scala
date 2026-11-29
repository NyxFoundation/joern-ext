package io.joern.solidity2cpg.astgen

import io.joern.solidity2cpg.Config
import io.shiftleft.semanticcpg.utils.FileUtil
import io.shiftleft.semanticcpg.utils.FileUtil.*
import org.scalatest.matchers.should.Matchers
import org.scalatest.wordspec.AnyWordSpec

import java.nio.file.{Files, Path}

class SolidityAstGenRunnerTests extends AnyWordSpec with Matchers {

  private def writeFile(file: Path, content: String): Unit = {
    file.createWithParentsIfNotExists(createParents = true)
    Files.writeString(file, content)
  }

  "SolidityAstGenRunner" should {

    "produce one JSON per source file and skip node_modules" in {
      FileUtil.usingTemporaryDirectory("solidity2cpgTestInput") { inputDir =>
        writeFile(inputDir / "A.sol", "contract A {}")
        writeFile(inputDir / "sub" / "B.sol", "contract B { function f() public {} }")
        writeFile(inputDir / "node_modules" / "dep" / "D.sol", "contract D {}")
        FileUtil.usingTemporaryDirectory("solidity2cpgTestOut") { outputDir =>
          val config = Config().withInputPath(inputDir.toString).withOutputPath(outputDir.toString)
          val result = new SolidityAstGenRunner(config).execute(outputDir)
          result.parsedFiles.sorted shouldBe Seq(outputDir / "A.sol.json", outputDir / "sub" / "B.sol.json")
            .map(_.toString)
          result.skippedFiles shouldBe empty
        }
      }
    }

    "honour --exclude-regex relative to the input directory" in {
      FileUtil.usingTemporaryDirectory("solidity2cpgTestInput") { inputDir =>
        writeFile(inputDir / "A.sol", "contract A {}")
        writeFile(inputDir / "test" / "T.sol", "contract T {}")
        FileUtil.usingTemporaryDirectory("solidity2cpgTestOut") { outputDir =>
          val config = Config()
            .withInputPath(inputDir.toString)
            .withOutputPath(outputDir.toString)
            .withIgnoredFilesRegex("test/.*")
          val result = new SolidityAstGenRunner(config).execute(outputDir)
          result.parsedFiles shouldBe Seq((outputDir / "A.sol.json").toString)
        }
      }
    }
  }
}
